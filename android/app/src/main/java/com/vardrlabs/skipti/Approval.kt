package com.vardrlabs.skipti

import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * D-254 (decisions 228, 229): the approval gate, on the phone. Anyone can sign in; until the founder approves the
 * account, the cloud does nothing for it, and the ledger on this phone works exactly as it does with no account
 * (GUARANTEES #5: the app itself is never gated). The server is the control (the rules refuse every client write of an
 * unapproved account, and every Cloud Function but the ones that let a person leave refuses its calls); this phone's
 * gate is the courtesy: no write that would fail, and honest words. iOS's twin is Approval.swift.
 *
 * What the phone knows of its own account: `approvals/{uid}.state`, read through one listener while signed in and in
 * front, and through `requestApproval`'s answer. The last state heard is kept in the vault as a LOCAL-ONLY value
 * (`account/approval`, a raw kv value, never a setting record that syncs), so a launch offline shows it without a flash;
 * it is cleared by every sign-out (sign-out everywhere, a deletion and a remote sign-out all sign out through
 * [Account.signOut]; an erase deletes the vault).
 */

/** The account's approval as this phone knows it. [UNKNOWN]: nothing heard yet for this account (a fresh sign-in, or an
 *  install from before the gate). The cloud runs only on [APPROVED]: an unknown state is closed, and the screens show it
 *  as they always have (the first answer comes within a second of a launch online). */
enum class ApprovalState(val stored: String) {
    UNKNOWN("unknown"), PENDING("pending"), APPROVED("approved"), DENIED("denied");

    companion object {
        /** The server's word: `approvals/{uid}.state`, requestApproval's `{ state }`, or a refusal's
         *  `details.approval`. No word (no document) and `none` (a document holding only a deletion marker) are pending,
         *  as the server's own gate reads them; anything else unknown is pending too (closed, never approved). */
        fun server(word: String?): ApprovalState = when (word) {
            "approved" -> APPROVED
            "denied" -> DENIED
            else -> PENDING
        }

        /** The vault's word for a state, or null. */
        fun parse(word: String): ApprovalState? = entries.firstOrNull { it.stored == word }
    }
}

/** D-254: every word the gate shows. One table, the twin of iOS's `ApprovalCopy` (Approval.swift), which
 *  ApprovalTest reads line by line. The founder approved them (decision 233, the mock-up); the two `CALL_` lines are
 *  the server's own refusal words (the design's section 5). */
object ApprovalCopy {
    /** You, the Account row's summary while waiting, and the invite page's title. */
    const val ACCOUNT_WAITING = "Waiting for approval"
    /** You, the Account row's summary when denied, and the invite page's title then. */
    const val ACCOUNT_DENIED = "Not approved"
    /** The Sync card's value while waiting. */
    const val SYNC_WAITING_VALUE = "Waiting"
    const val SYNC_WAITING_BODY = "SKIPTI is in early testing, so new accounts are approved by hand. Your ledger on this phone works as usual. Sync and shared groups start once your account is approved."
    /** The Sync card's value when denied. */
    const val SYNC_DENIED_VALUE = "Off"
    const val SYNC_DENIED_BODY = "This account was not approved for sync. Your ledger on this phone works as usual and stays on this phone."
    /** Opening an invite while waiting; `{group}` is the group's name, or [THIS_GROUP] when it is not known. */
    const val JOIN_WAITING_BODY = "You can join {group} once your account is approved. The link works for 7 days, so open it again then."
    const val THIS_GROUP = "this group"
    const val JOIN_DENIED_BODY = "This account was not approved, so it cannot join groups."
    /** In place of a group's invite rows, Find friends in contacts and Add by @username. */
    const val INVITE_WAITING = "Inviting people starts once your account is approved."
    const val INVITE_DENIED = "This account was not approved, so it cannot invite people."
    /** The toast, once, when approval arrives after the phone showed it waiting (or denied). */
    const val APPROVED_TOAST = "Your account is approved. Syncing now."
    /** A call refused for approval (on this phone, or by the server's `details.approval`). */
    const val CALL_WAITING = "This account is waiting for approval."
    const val CALL_DENIED = "This account was not approved."
    const val DONE = "Done"
    /** D-266 (decision 353): the button while the account waits, its hint, and the line when no mail app takes it
     *  (`{ending}` is the account id's last six characters, [ApprovalMail.ending]). */
    const val ASK = "Ask for approval"
    const val ASK_HINT = "Opens your email app with a message to skipti@vardrlabs.com. You can read it before you send it."
    const val NO_MAIL = "No email app is set up on this phone. Write to skipti@vardrlabs.com and give your account ending {ending}."

    /** D-266: the no-mail-app line for the account [uid]. */
    fun noMail(uid: String): String = NO_MAIL.replace("{ending}", ApprovalMail.ending(uid))

    fun joinWaiting(group: String?): String {
        val name = group?.trim().orEmpty()
        return JOIN_WAITING_BODY.replace("{group}", name.ifEmpty { THIS_GROUP })
    }

    /** The Account row's summary for [state], or null: as before the gate. */
    fun accountSummary(state: ApprovalState): String? = when (state) {
        ApprovalState.PENDING -> ACCOUNT_WAITING
        ApprovalState.DENIED -> ACCOUNT_DENIED
        ApprovalState.UNKNOWN, ApprovalState.APPROVED -> null
    }

    /** The one line in place of inviting, or null: inviting as before. */
    fun invite(state: ApprovalState): String? = when (state) {
        ApprovalState.PENDING -> INVITE_WAITING
        ApprovalState.DENIED -> INVITE_DENIED
        ApprovalState.UNKNOWN, ApprovalState.APPROVED -> null
    }

    /** The invite page's words while the account cannot join (title and body), or null: open the invite. */
    fun join(state: ApprovalState, group: String?): Pair<String, String>? = when (state) {
        ApprovalState.PENDING -> ACCOUNT_WAITING to joinWaiting(group)
        ApprovalState.DENIED -> ACCOUNT_DENIED to JOIN_DENIED_BODY
        ApprovalState.UNKNOWN, ApprovalState.APPROVED -> null
    }

    /** A failed call's approval words (the waiting, or the not approved), or null for any other failure. Never the
     *  "not a member" words: a refusal for approval is not about the group. */
    fun failure(error: Throwable): String? = when (error) {
        is CloudFunctions.Failure.AwaitingApproval -> CALL_WAITING
        is CloudFunctions.Failure.NotApproved -> CALL_DENIED
        else -> null
    }

    /** The state a failed call says the account is in, or null when the failure is not about approval. */
    fun state(of: Throwable): ApprovalState? = when (of) {
        is CloudFunctions.Failure.AwaitingApproval -> ApprovalState.PENDING
        is CloudFunctions.Failure.NotApproved -> ApprovalState.DENIED
        else -> null
    }
}

/** D-266 (decision 341): the "Ask for approval" email, built on the phone; the phone's own mail app opens it and the
 *  person sends it (SKIPTI sends nothing, GUARANTEES #6). One pure builder, the twin of iOS's `ApprovalMail`
 *  (Approval.swift); both test the same golden table (ApprovalTest reads iOS's rows), derived independently in
 *  `.drafts/052/u3/mail_golden.py`. */
object ApprovalMail {
    const val TO = "skipti@vardrlabs.com"
    const val SUBJECT = "Please approve my SKIPTI account"
    /** This phone, as the email names it (iOS: "iPhone"). */
    const val PHONE = "Android phone"

    /** The account id's last six characters, exactly as the admin page shows them (its `uid.slice(-6)`, same case). */
    fun ending(uid: String): String = uid.takeLast(6)

    /** Decision 341's words; with no name (null or blank) the name clause is left out. */
    fun body(phone: String, name: String?, uid: String): String {
        val n = name?.trim().orEmpty()
        val who = if (n.isEmpty()) "My account id ends in ${ending(uid)}."
        else "My name in the app is $n and my account id ends in ${ending(uid)}."
        return "Hello,\n\nI just signed up for SKIPTI on my $phone and I'm waiting for approval. $who\n\nThank you."
    }

    /** The `mailto:` URL (RFC 6068): the subject and the body percent-encoded as UTF-8, every character outside RFC
     *  3986's unreserved set encoded, line breaks as CRLF. */
    fun url(phone: String, name: String?, uid: String): String =
        "mailto:" + TO + "?subject=" + encode(SUBJECT) + "&body=" + encode(body(phone, name, uid).replace("\n", "\r\n"))

    /** RFC 3986 percent-encoding: A-Z, a-z, 0-9 and `-._~` stay, every other byte of the UTF-8 is `%XX` (upper hex). */
    fun encode(text: String): String = buildString {
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' || ch == '_' || ch == '~') append(ch)
            else append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 0xF])
        }
    }
}

/** D-266 (decision 353): "Ask for approval" shows only for a signed-in account that waits (never without an account,
 *  never once approved, never when not approved). */
object ApprovalAsk {
    fun shows(signedIn: Boolean, state: ApprovalState): Boolean = signedIn && state == ApprovalState.PENDING
}

/** D-254: what this phone does when it hears the account's state ([Approval.decide]). */
sealed class ApprovalStep {
    /** Nothing changed (or no answer). */
    data object Nothing : ApprovalStep()
    /** Keep the new state; the cloud was not running and still is not. */
    data class Keep(val state: ApprovalState) : ApprovalStep()
    /** Approved: keep it, show the toast when the phone had shown the account waiting or denied, start the cloud. */
    data class Approve(val toast: Boolean) : ApprovalStep()
    /** Approval taken away: keep the new state and stop the cloud as sync off does (local data untouched). */
    data class Withdraw(val state: ApprovalState) : ApprovalStep()
}

object Approval {
    /** D-191's rule: Compose state made on the main thread before any frame (MainActivity.onCreate). */
    fun createState() = Unit

    /** The signed-in account's state, for the screens. The gates read the vault's copy ([cached]). */
    var state by mutableStateOf(ApprovalState.UNKNOWN)
        private set

    @Volatile private var loadedFor: String? = null
    private var listener: ListenerRegistration? = null
    private var listeningAs: String? = null
    private val listenLock = Any()
    /** Fix wave M2: the one ask in flight (and its account); a second asker joins it. */
    private val askLock = Any()
    private var inFlight: Pair<String, Deferred<ApprovalState?>>? = null
    /** Fix wave M5: the account and the state of the last ask the server answered, this process. */
    @Volatile private var answered: Pair<String, ApprovalState>? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Fix wave M4: SKIPTI is in front ([CloudSync.appIsActive] sets it first). Approval heard while it is not is kept,
     *  and the next front event starts the cloud from the vault's copy. */
    @Volatile var inFront = false

    /** Tests only; production never reassigns. The account signed in now ([heard] acts only for it). */
    @Volatile var signedInAs: () -> String? = { runCatching { Account.uid() }.getOrNull() }
    /** Tests only; production never reassigns. Approval arrived in front: the cloud starts. */
    @Volatile var startCloud: () -> Unit = { CloudSync.appIsActive(true) }
    /** Tests only; production never reassigns. Approval taken away: the cloud stops. */
    @Volatile var stopCloud: () -> Unit = { CloudSync.approvalWithdrawn() }
    /** Tests only; production never reassigns. D-264 fix wave (I1): the session ended elsewhere ([front] with no
     *  account): the cloud and push stop as [Account.signOut] stops them (FCM's token deleted, auto-init off). */
    @Volatile var sessionEnded: () -> Unit = { CloudSync.accountSignedOut() }
    /** Tests only; production never reassigns. The network part of an ask: `requestApproval`'s reply. */
    @Volatile var request: suspend (JsonObject) -> JsonObject = { CloudFunctions.callJson("requestApproval", it) }
    /** Tests only; production never reassigns. Look fix 2: `approvals/{uid}` read from the server (a READ, never a
     *  write; unknown with no answer). iOS's `serverRead`. */
    @Volatile var serverRead: suspend (String) -> ApprovalState = { CloudSync.serverApproval(it) }
    /** Tests only; production never reassigns. D-264: the FCM token this process already holds ([Push.knownToken]),
     *  never fetched or waited for. iOS's `knownPushToken`. */
    @Volatile var knownPushToken: () -> String? = { Push.knownToken() }
    /** Tests only; production never reassigns. D-264 (task 3b): FCM started far enough to hold a token, with sync on
     *  (push comes with sync). */
    @Volatile var startWaitingPush: (LedgerStore) -> Unit = { s ->
        if (runCatching { CloudSync.syncEnabled(s) }.getOrDefault(false)) Push.startWaiting(s)
    }
    /** D-264 (task 3b): the last push token an ask carried, this process (cleared at sign-out). */
    @Volatile private var tokenSent: String? = null
    /** Tests only; production never reassigns. D-264: this phone's [TEST_LAB_SETTING] (null when it cannot be read). */
    @Volatile var testLabSetting: () -> String? = {
        runCatching { Settings.System.getString(VaultGate.appContextRef.contentResolver, TEST_LAB_SETTING) }.getOrNull()
    }

    // ---- The pure parts ----

    /** The calls an unapproved account may make (the server's `approvals.EXEMPT`): leaving never waits, and asking for
     *  approval is how it starts. Every other call is refused on this phone first ([CloudFunctions.callJson]). */
    val EXEMPT: Set<String> = setOf(
        "signOutDevice", "signOutEverywhere", "requestDeletion", "cancelDeletion", "requestApproval", "adminApprovals",
    )

    /** D-264: the system setting a Firebase Test Lab phone answers with "true" (Google Play's pre-launch test robots
     *  run there). */
    const val TEST_LAB_SETTING = "firebase.test.lab"

    /** D-264: a Test Lab robot is a phone whose [TEST_LAB_SETTING] reads exactly "true"; anything else is a person. */
    fun isTestLab(setting: String?): Boolean = setting == "true"

    /** D-264 (iOS's `payload(name:pushToken:)`): `requestApproval`'s data. The platform; the name people see, when set;
     *  `pushToken`, this phone's FCM token when it already has one (so approving can send it one push); and
     *  `testLab: true` only on a Test Lab robot, the field left out otherwise. */
    fun payload(name: String?, pushToken: String?, testLab: Boolean): JsonObject {
        val data = mutableMapOf<String, JsonElement>("platform" to JsonPrimitive("android"))
        name?.let { data["name"] = JsonPrimitive(it) }
        pushToken?.takeIf { it.isNotBlank() }?.let { data["pushToken"] = JsonPrimitive(it) }
        if (testLab) data["testLab"] = JsonPrimitive(true)
        return JsonObject(data)
    }

    /** The cloud runs only for an approved account. */
    fun allowsCloud(approval: ApprovalState): Boolean = approval == ApprovalState.APPROVED

    /** The cloud gate's third condition: the signed-in account, only when it is the vault's owner ([CloudGate.owned])
     *  AND approved. */
    fun gate(uid: String?, owner: String?, approval: ApprovalState): String? =
        if (allowsCloud(approval)) CloudGate.owned(uid, owner) else null

    /** [CloudFunctions.callJson]'s gate: a call the server would refuse for approval is refused here, with no network.
     *  [approval] is the state after [callRefusal]'s ask: pending or denied have their words; fix wave I2: still unknown (no
     *  answer from the server) is the offline failure, never the waiting words (an approved tester whose first answer
     *  has not come yet is not waiting). */
    fun localRefusal(name: String, approval: ApprovalState): CloudFunctions.Failure? {
        if (name in EXEMPT || allowsCloud(approval)) return null
        return when (approval) {
            ApprovalState.DENIED -> CloudFunctions.Failure.NotApproved()
            ApprovalState.PENDING -> CloudFunctions.Failure.AwaitingApproval()
            ApprovalState.UNKNOWN, ApprovalState.APPROVED -> CloudFunctions.Failure.Offline()
        }
    }

    /** Fix wave I2 (iOS's `callRefusal`): a gated call's refusal, or null to go on. Exempt or approved: go, asking
     *  nothing; pending or denied: refused, asking nothing. Unknown (nothing heard yet for this account: a first launch
     *  after the update, a sign-in whose ask ran out of time) asks the server once, waiting at most [ms]: approved goes,
     *  pending and denied have their words, and no answer is offline ([localRefusal]). */
    suspend fun callRefusal(name: String, cached: ApprovalState, ms: Long, ask: suspend () -> ApprovalState?): CloudFunctions.Failure? {
        if (name in EXEMPT || cached != ApprovalState.UNKNOWN) return localRefusal(name, cached)
        return localRefusal(name, withTimeoutOrNull(ms) { ask() } ?: ApprovalState.UNKNOWN)
    }

    /** Fix wave I2: how long a gated call waits for the server's answer when nothing was heard yet. */
    const val RESOLVE_TIMEOUT_MS = 5_000L

    /** Fix wave M5 (iOS's `frontAsks`): whether a front event asks: not approved, and not already [answered] for this
     *  account in this state this process. A sign-in and a refusal carrying `details.approval` ask regardless. */
    fun frontAsks(answered: Pair<String, ApprovalState>?, uid: String, state: ApprovalState): Boolean =
        !allowsCloud(state) && answered != (uid to state)

    /** D-254 look fix 2 (iOS's `frontRecheck`): a front event while the account is not approved reads its approval
     *  from the server once, bounded by [ms] (a missed listener event, as after the Firestore emulator's GOAWAY, is
     *  recovered). Approved: null, nothing read. No answer (unknown, or slower than [ms]): null, nothing heard. Else the
     *  state, which [front] passes to [heard]. A read only: never a write (M5's ask is separate). */
    suspend fun frontRecheck(state: ApprovalState, ms: Long = RESOLVE_TIMEOUT_MS, read: suspend () -> ApprovalState): ApprovalState? {
        if (allowsCloud(state)) return null
        return withTimeoutOrNull(ms) { read() }?.takeIf { it != ApprovalState.UNKNOWN }
    }

    /** D-254 look fix 3 (iOS's `nameAsks`): saving the person's own name asks again (with the new name, so the admin
     *  page shows it) when the vault's owner is signed in and not approved. */
    fun nameAsks(uid: String?, owner: String?, state: ApprovalState): Boolean =
        CloudGate.owned(uid, owner) != null && !allowsCloud(state)

    /** D-264 (task 3b, iOS's `tokenWanted`): an account waiting for approval, or not heard yet, obtains an FCM token
     *  so requestApproval can carry it (the server sends one "You're approved" push to it). Approved: push starts the
     *  usual way; denied: nothing to tell it. */
    fun tokenWanted(state: ApprovalState): Boolean = state == ApprovalState.PENDING || state == ApprovalState.UNKNOWN

    /** D-264 (task 3b, iOS's `tokenAsks`): a token that arrived while waiting asks again only when it is new: not
     *  blank, not the last one an ask carried ([sent]), and the account still wants one. At most one ask per value. */
    fun tokenAsks(state: ApprovalState, token: String, sent: String?): Boolean =
        tokenWanted(state) && token.isNotBlank() && token != sent

    /** Fix wave M4 (iOS's `startsCloudNow`): the cloud starts on approval only while SKIPTI is in front. */
    fun startsCloudNow(step: ApprovalStep, inFront: Boolean): Boolean = step is ApprovalStep.Approve && inFront

    /** What hearing [server] does, given what the phone last knew ([cached]). The toast only follows a state the phone
     *  showed (waiting or denied): an account heard as approved for the first time (an install from before the gate, or
     *  a second phone of an approved account) starts its cloud without one. */
    fun decide(cached: ApprovalState, server: ApprovalState): ApprovalStep {
        if (server == ApprovalState.UNKNOWN || server == cached) return ApprovalStep.Nothing
        if (server == ApprovalState.APPROVED) {
            return ApprovalStep.Approve(toast = cached == ApprovalState.PENDING || cached == ApprovalState.DENIED)
        }
        if (cached == ApprovalState.APPROVED) return ApprovalStep.Withdraw(server)
        return ApprovalStep.Keep(server)
    }

    // ---- The vault's copy (local only) ----

    /** `<uid>:<state>`: the state belongs to that account only. */
    const val CACHE_KEY = "account/approval"

    fun encode(uid: String, state: ApprovalState): String = uid + ":" + state.stored

    /** The state the vault holds for [uid]; unknown for another account, nothing, or anything malformed. */
    fun decode(raw: String?, uid: String?): ApprovalState {
        if (raw == null || uid == null) return ApprovalState.UNKNOWN
        val cut = raw.lastIndexOf(':')
        if (cut < 0 || raw.substring(0, cut) != uid) return ApprovalState.UNKNOWN
        return ApprovalState.parse(raw.substring(cut + 1)) ?: ApprovalState.UNKNOWN
    }

    /** For the gates, which fail closed: a vault that cannot be read reads as unknown, so nothing syncs. */
    fun cached(store: LedgerStore, uid: String?): ApprovalState {
        if (uid == null) return ApprovalState.UNKNOWN
        val raw = runCatching { store.rawKvGet(CACHE_KEY) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return ApprovalState.UNKNOWN
        return decode(raw.decodeToString(), uid)
    }

    fun setCached(store: LedgerStore, uid: String, state: ApprovalState) {
        runCatching { store.rawKvSet(CACHE_KEY, encode(uid, state).toByteArray(Charsets.UTF_8)) }
    }

    fun clearCached(store: LedgerStore) {
        runCatching { store.rawKvSet(CACHE_KEY, ByteArray(0)) }
    }

    // ---- The account's state, live ----

    private fun defaultStore(): LedgerStore? =
        runCatching { VaultGate.appContextRef }.getOrNull()?.let { LedgerStore(CloudSync.vaultPathOf(it)) }

    /** The last state the vault holds for [uid], for the first frame (a sign-in, a front event). */
    fun load(uid: String?, store: LedgerStore) {
        loadedFor = uid
        state = if (uid == null) ApprovalState.UNKNOWN else cached(store, uid)
    }

    /** Right after a sign-in kept its owner, before the cloud starts ([Account.signIn]): ask for approval (bounded: the
     *  sign-in never waits long on it) and listen for the decision. */
    suspend fun signedIn(uid: String, store: LedgerStore) {
        load(uid, store)
        // Fix wave M2: the ask runs in this object's scope and the sign-in waits for its answer at most this long (a
        // blocking HTTP call cannot be interrupted, so a timeout around the call itself waited for it).
        answerWithin(ASK_TIMEOUT_MS, uid, store)
        listen(uid, store)
    }

    const val ASK_TIMEOUT_MS = 10_000L

    /** Every return to the front ([CloudSync.appIsActive]): signed in to the vault's owner, the listener runs, and an
     *  account not approved asks again (its name may have changed; a lost request is made again). */
    fun front(uid: String?, store: LedgerStore) {
        // No session (it ended elsewhere: Android has no auth listener, iOS's twin forgets in its own): the vault forgets
        // the state, once.
        if (uid == null) {
            if (runCatching { store.rawKvGet(CACHE_KEY) }.getOrNull()?.isNotEmpty() == true) {
                signedOut(store)
                // D-264 fix wave (I1): push stops as Account.signOut stops it, so FCM's auto-init (on since the
                // waiting) goes off and the token is deleted; Firebase is configured at every launch, and auto-init
                // left on would let a later launch with no account fetch a token from Google (GUARANTEES #6).
                sessionEnded()
            }
            return
        }
        val owned = CloudGate.owned(uid, Account.storedOwner(store)) ?: return
        if (loadedFor != owned) load(owned, store)
        listen(owned, store)
        // D-264 (task 3b): waiting (or not heard yet), FCM obtains a token for the ask; nothing else starts.
        if (tokenWanted(state)) startWaitingPush(store)
        // Look fix 2: not approved, the server's word is read again (bounded, a read only): a listener event missed
        // while SKIPTI was away is heard now. The ask below stays once per process (M5).
        val now = state
        if (!allowsCloud(now)) scope.launch {
            frontRecheck(now) { serverRead(owned) }?.let { withContext(Dispatchers.Main) { heard(it, owned, store) } }
        }
        // Fix wave M5: once per process while the state is unchanged (a write on the server each time, and two phones
        // of one account flipped its platform back and forth); an ask in flight is joined, not repeated.
        if (!frontAsks(answered, owned, state)) return
        asking(owned, store)
    }

    /** Fix wave M2: the ask, started in this object's own scope (or the one in flight for [uid], joined): its answer is
     *  heard when it comes, whoever stopped waiting for it. */
    fun asking(uid: String, store: LedgerStore): Deferred<ApprovalState?> = synchronized(askLock) {
        inFlight?.let { (who, job) -> if (who == uid && job.isActive) return job }
        scope.async { ask(uid, store) }.also { inFlight = uid to it }
    }

    /** Look fix 3 (iOS's `nameSaved(store:)`): the person's own name was saved on this phone (Profile, the welcome,
     *  Add your name, the username step, a new group's name, an import). Signed in to the vault's owner and not approved
     *  ([nameAsks]): a FRESH ask with the new name, after any ask in flight (never joined: that one may carry the old
     *  name), whatever M5 last heard. Call it off the main thread (it reads the vault). */
    fun nameSaved(store: LedgerStore) {
        val uid = runCatching { Account.uid() }.getOrNull() ?: return
        if (!nameAsks(uid, runCatching { Account.storedOwner(store) }.getOrNull(), cached(store, uid))) return
        askFresh(uid, store)
    }

    /** A FRESH ask for [uid], after any ask in flight (never joined: that one may carry an old name or no token). */
    private fun askFresh(uid: String, store: LedgerStore) {
        synchronized(askLock) {
            val before = inFlight?.takeIf { (who, job) -> who == uid && job.isActive }?.second
            inFlight = uid to scope.async {
                before?.join()
                ask(uid, store)
            }
        }
    }

    /** D-264 (task 3b, iOS's `tokenArrived`): FCM gave this phone a token (or a new one) while the account waits
     *  ([Push.startWaiting]). For the vault's owner signed in and still waiting, a fresh ask carries it, once per token
     *  value ([tokenAsks]); approved, denied, another account or none: nothing. */
    fun tokenArrived(token: String, store: LedgerStore) {
        scope.launch {
            val owned = CloudGate.owned(signedInAs(), runCatching { Account.storedOwner(store) }.getOrNull()) ?: return@launch
            synchronized(askLock) {
                if (!tokenAsks(cached(store, owned), token, tokenSent)) return@launch
                tokenSent = token
            }
            askFresh(owned, store)
        }
    }

    /** Fix wave M2: the server's answer within [ms], or null (offline, or slower than that); the ask goes on. */
    suspend fun answerWithin(ms: Long, uid: String, store: LedgerStore): ApprovalState? =
        withTimeoutOrNull(ms) { asking(uid, store).await() }

    /** `requestApproval({ name?, platform, pushToken?, testLab? })` ([payload]): the name people see (the person's own
     *  name on this phone, if set), this platform, D-264's push token when this process already holds one and the robot
     *  flag. Its answer is heard like the listener's, and returned; a failure (offline) changes nothing and is null.
     *  Through [asking], never alone. */
    private suspend fun ask(uid: String, store: LedgerStore): ApprovalState? {
        val name = withContext(Dispatchers.IO) { CloudProfile.cloudName(runCatching { store.loadSelf()?.name }.getOrNull()) }
        val data = payload(name, knownPushToken(), isTestLab(testLabSetting()))
        // D-264 (task 3b): a token this ask carries needs no second ask when it arrives.
        (data["pushToken"] as? JsonPrimitive)?.content?.let { tokenSent = it }
        val result = try {
            request(data)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val answer = ApprovalState.server(with(CloudFunctions) { result.text("state") })
        answered = uid to answer
        withContext(Dispatchers.Main) { heard(answer, uid, store) }
        return answer
    }

    /** D-264: an approved push arrived while SKIPTI is in front ([SkiptiMessagingService]; iOS's
     *  `approvedPushArrived`). For the vault's owner signed in and not approved, the server's word is read once through
     *  the front's bounded read ([frontRecheck], a read, never a write) and [heard], so the phone opens up at once
     *  rather than at its next front event. Call it off the main thread (it reads the vault). */
    fun approvedPushArrived(store: LedgerStore? = defaultStore()) {
        val s = store ?: return
        val owned = CloudGate.owned(signedInAs(), runCatching { Account.storedOwner(s) }.getOrNull()) ?: return
        val now = cached(s, owned)
        scope.launch {
            frontRecheck(now) { serverRead(owned) }?.let { withContext(Dispatchers.Main) { heard(it, owned, s) } }
        }
    }

    /** [asking] off the caller's path, for the vault's account (a call the server refused for approval). */
    fun askSoon(uid: String) {
        val store = defaultStore() ?: return
        asking(uid, store)
    }

    /** One listener on `approvals/{uid}` while signed in and in front. A snapshot from the cache says nothing (the cache
     *  is memory only, so it starts empty); a refused or failed one changes nothing. Firestore calls back on the main
     *  thread. */
    fun listen(uid: String, store: LedgerStore) = synchronized(listenLock) {
        if (listeningAs == uid && listener != null) return
        stopListening()
        listeningAs = uid
        listener = Cloud.db().collection("approvals").document(uid).addSnapshotListener { snapshot, error ->
            if (error != null || snapshot == null || snapshot.metadata.isFromCache) return@addSnapshotListener
            val word = if (snapshot.exists()) snapshot.getString("state") else null
            heard(ApprovalState.server(word), uid, store)
        }
    }

    fun stopListening() = synchronized(listenLock) {
        listener?.remove()
        listener = null
        listeningAs = null
    }

    /** What the server said, acted on ([decide]) for the account still signed in as [uid]. On the main thread: the
     *  toast posts from here. */
    fun heard(server: ApprovalState, uid: String, store: LedgerStore) {
        if (signedInAs() != uid) return
        when (val step = decide(cached(store, uid), server)) {
            ApprovalStep.Nothing -> {
                if (loadedFor == uid && state != server && server != ApprovalState.UNKNOWN) state = server
                return
            }
            is ApprovalStep.Keep -> {
                setCached(store, uid, step.state)
                loadedFor = uid
                state = step.state
            }
            is ApprovalStep.Approve -> {
                setCached(store, uid, ApprovalState.APPROVED)
                loadedFor = uid
                state = ApprovalState.APPROVED
                if (step.toast) DoneCenter.post(DoneMoments.line(ApprovalCopy.APPROVED_TOAST))
                // Fix wave M4: only in front (an answer that came after SKIPTI left it waits for the next front event).
                if (startsCloudNow(step, inFront)) startCloud()
            }
            is ApprovalStep.Withdraw -> {
                setCached(store, uid, step.state)
                loadedFor = uid
                state = step.state
                stopCloud()
            }
        }
        SyncStatus.changed()
    }

    /** Every sign-out ([Account.signOut]): the listener stops and the vault forgets. */
    fun signedOut(store: LedgerStore? = defaultStore()) {
        stopListening()
        answered = null
        tokenSent = null
        loadedFor = null
        state = ApprovalState.UNKNOWN
        store?.let(::clearCached)
    }
}
