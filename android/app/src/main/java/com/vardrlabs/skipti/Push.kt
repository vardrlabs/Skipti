package com.vardrlabs.skipti

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import uniffi.skipti_core.LocaleTag
import uniffi.skipti_core.ProjectedExpenseOut
import uniffi.skipti_core.RecordWire
import uniffi.skipti_core.ffiDecodeExpenseRevision

/**
 * D-196 (the Firebase plan's unit 6): push notifications. When you add,
 * change or delete an expense in a shared group, your phone writes what the
 * push is about into the record's `notice`, and the `onGroupRecord` Function
 * sends it to the others' phones, titled with the group's name. A tap opens
 * the expense. iOS's twin is Push.swift.
 *
 * D-257 (G-18): the phone writes only checked fields, `kind` (added,
 * changed, deleted), `title` (the expense's note as one line, cut to 60 with
 * an ellipsis, or "an expense") and `amount` (core's string, never on a
 * delete); the Function builds the line ("Rahul added Dinner · ₹1,200.00")
 * with the author's name as the server holds it, so no phone chooses whose
 * line it reads as. Lengths are UTF-16 code units, as the rules count them.
 *
 * GUARANTEES #5: nothing here reaches Google without an account. Firebase
 * Messaging's automatic start is off (the manifest), so no token exists and
 * no request is made until the phone is signed in with sync on; signing out
 * or turning sync off deletes the token.
 */
object PushNotice {
    data class Notice(val expense: String, val kind: ActivityFeed.Kind, val title: String, val amount: String?)

    /** UTF-16 code units, as the rules' size() counts (they take 61 and 40). */
    const val MAX_TITLE = 60
    const val MAX_AMOUNT = 40
    private const val EXPENSE_TYPE: UByte = 1u
    private val BREAKS = Regex("[\\p{Cc}\\u2028\\u2029]+")

    /** What the push for [record] is about, when it is this phone's own
     *  change to an expense in a group: a new expense, an edit, a delete.
     *  Null for anything else. The amount is core's string. */
    fun notice(
        record: RecordWire,
        thisDevice: String,
        expenses: Map<String, ProjectedExpenseOut>,
        locale: LocaleTag,
    ): Notice? {
        val groupId = record.groupId ?: return null
        if (record.authorDeviceId != thisDevice) return null
        val (kind, expenseId) = when (record.recordType) {
            EXPENSE_TYPE -> ActivityFeed.Kind.ADDED to "${record.hlcMillis}:${record.hlcCounter}:${record.hlcDeviceId}"
            LedgerStore.REVISION_TYPE -> {
                val revision = runCatching { ffiDecodeExpenseRevision(record.blob) }.getOrNull() ?: return null
                (if (revision.deleted == true) ActivityFeed.Kind.DELETED else ActivityFeed.Kind.CHANGED) to revision.target
            }
            else -> return null
        }
        if (!PushRoute.isExpenseId(expenseId)) return null
        val expense = expenses[expenseId] ?: return null
        if (expense.expense.group != groupId) return null
        val amount = if (kind == ActivityFeed.Kind.DELETED) {
            null
        } else {
            runCatching {
                uniffi.skipti_core.ffiMoneyFormat(expense.expense.paidMinor, expense.expense.currencyCode, locale)
            }.getOrNull()?.takeIf { it.isNotBlank() && it.length <= MAX_AMOUNT && oneLine(it) == it }
        }
        return Notice(expenseId, kind, title(expense.note), amount)
    }

    /** [text] with each run of control characters and line or paragraph
     *  separators made one space (the rules refuse them in a notice). */
    fun oneLine(text: String): String = BREAKS.replace(text, " ")

    /** The note as one line, trimmed; "an expense" without one; past 60 units
     *  cut at a whole code point to 59 or fewer, then the ellipsis. */
    fun title(note: String?): String {
        val line = oneLine(note.orEmpty()).trim()
        if (line.isEmpty()) return ActivityFeed.AN_EXPENSE
        if (line.length <= MAX_TITLE) return line
        var end = MAX_TITLE - 1
        if (Character.isHighSurrogate(line[end - 1])) end -= 1
        return line.substring(0, end) + "…"
    }

    /** The kinds as the rules take them. */
    fun wire(kind: ActivityFeed.Kind): String = when (kind) {
        ActivityFeed.Kind.ADDED -> "added"
        ActivityFeed.Kind.CHANGED -> "changed"
        ActivityFeed.Kind.DELETED -> "deleted"
    }

    /** The `notice` field as the rules take it (D-257's shape). */
    fun field(n: Notice): Map<String, String> =
        mapOf("expense" to n.expense, "kind" to wire(n.kind), "title" to n.title) +
            (n.amount?.let { mapOf("amount" to it) } ?: emptyMap())

    /** The notices for the records about to go up, by document id. Reads the
     *  ledger only when one of them could carry a notice. */
    fun notices(records: List<RecordWire>, store: LedgerStore): Map<String, Notice> {
        val device = runCatching { LedgerStore.Sync.deviceId(store) }.getOrNull() ?: return emptyMap()
        val candidates = records.filter {
            it.groupId != null && it.authorDeviceId == device &&
                (it.recordType == EXPENSE_TYPE || it.recordType == LedgerStore.REVISION_TYPE)
        }
        if (candidates.isEmpty()) return emptyMap()
        val projected = runCatching { store.projectedExpenses() }.getOrNull() ?: return emptyMap()
        val expenses = projected.expenses.associateBy { it.id }
        val out = mutableMapOf<String, Notice>()
        for (record in candidates) {
            notice(record, device, expenses, AppLocale.current)?.let { out[CloudRecords.documentId(record)] = it }
        }
        return out
    }
}

/** Where a tapped push goes. Only an expense in a group, named by ids of the
 *  shapes the rules allow: a push's data is read, never trusted. */
object PushRoute {
    data class Target(val groupId: String, val expense: String)

    private val expenseId = Regex("^[0-9]{1,20}:[0-9]{1,10}:[0-9a-f]{32}$")

    fun isExpenseId(value: String): Boolean = expenseId.matches(value)

    fun target(data: (String) -> String?): Target? {
        if (data("kind") != "record") return null
        val group = data("groupId")?.takeIf { CloudRecords.isHex32(it) } ?: return null
        val expense = data("expense")?.takeIf { isExpenseId(it) } ?: return null
        return Target(group, expense)
    }

    fun target(intent: Intent?): Target? = intent?.extras?.let { extras -> target { extras.getString(it) } }

    /** D-197: an invite push (inviteUser) carries only its kind. */
    fun isInvite(data: (String) -> String?): Boolean = data("kind") == "invite"

    fun isInvite(intent: Intent?): Boolean = intent?.extras?.let { extras -> isInvite { extras.getString(it) } } ?: false

    /** D-198: a "Was this you?" push (onDeviceCreated). */
    fun isDevice(data: (String) -> String?): Boolean = data("kind") == "device"

    fun isDevice(intent: Intent?): Boolean = intent?.extras?.let { extras -> isDevice { extras.getString(it) } } ?: false

    /** D-264: "You're approved" (adminApprovals) carries only its kind: no group, no expense. It routes nowhere (a tap
     *  opens the app to its main screen), and arriving in front re-reads the approval ([Approval.approvedPushArrived]). */
    fun isApproved(data: (String) -> String?): Boolean = data("kind") == "approved"

    /** D-210: a group's own push (a removal request, a decision, a role, a
     *  deletion) names its group and nothing else. */
    fun groupId(data: (String) -> String?): String? {
        if (data("kind") != "group") return null
        return data("groupId")?.takeIf { CloudRecords.isHex32(it) }
    }

    fun groupId(intent: Intent?): String? = intent?.extras?.let { extras -> groupId { extras.getString(it) } }

    fun isGroup(data: (String) -> String?): Boolean = groupId(data) != null

    fun isGroup(intent: Intent?): Boolean = groupId(intent) != null
}

object PushCopy {
    const val TITLE = "Notifications"
    const val ON = "On"
    const val OFF = "Off"
    const val EXPLAIN_ON = "You hear when someone adds, changes or deletes an expense in your groups."
    const val EXPLAIN_ASK = "Hear when someone adds, changes or deletes an expense in your groups."
    const val EXPLAIN_DENIED = "Notifications for SKIPTI are off in your phone's settings."
    const val EXPLAIN_SYNC_OFF = "Notifications come with sync. Turn sync on to hear about your groups."
    const val TURN_ON = "Turn on notifications"
    const val OPEN_SETTINGS = "Open phone settings"
    const val FETCHING = "Bringing in this expense…"
    const val CHANNEL_NAME = "Group activity"
}

/** The phone's side of push: FCM's token in this phone's device document
 *  while signed in with sync on, the permission, and pushes that arrive while
 *  SKIPTI is in front. */
object Push {
    const val CHANNEL_ID = "group-activity"
    private const val PREFS = "push"
    /** D-196: the system's permission prompt has been shown (by the step's "Turn on" or the Settings card). */
    const val ASKED = "asked"
    /** D-266 fix wave (decision 368): the notifications step has been answered on this phone ("Turn on", "Not now" or
     *  Back): the twin of iOS's `push.step-asked`. "Not now" writes only this, so the Settings card still offers the
     *  system prompt afterwards, as iOS's does. */
    const val STEP_ASKED = "step-asked"

    /** D-235 (Android audit M1): the account whose device document holds this phone's token, in the vault. Memory
     *  alone forgot it: after a launch that could not register (offline), sign-out and sync off saw no token and left
     *  it in the cloud and valid at FCM, and the phone kept getting the account's group pushes. */
    const val REGISTERED_KEY = "push/registered"

    /** D-235: FCM may still hold a token this phone no longer wants (a delete that could not finish offline); retried
     *  at the next launch that is not signed in with sync on ([settleOwed]). */
    const val DELETE_OWED_KEY = "push/delete-owed"

    /** D-235 (Android audit M2): how long a sign-out or sync off waits on each cloud call before going on. */
    const val CLOUD_TIMEOUT_MS = 5_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running = false
    @Volatile private var token: String? = null
    @Volatile private var savedFor: String? = null

    /** D-264: the FCM token this process already holds, or null; never fetched (requestApproval sends it when there is
     *  one, [Approval.payload]). While waiting for approval, the token [startWaiting] obtained. */
    fun knownToken(): String? = token ?: waitingToken

    /** D-264 (task 3b): the account is signed in and waiting for approval ([Approval.tokenWanted]): FCM runs only far
     *  enough to hold a token here, for requestApproval to carry. Never saved to a device document (the rules refuse
     *  an account not approved), and nothing else starts. [start] (approved) takes over and ends it. */
    @Volatile private var waiting = false
    @Volatile private var waitingToken: String? = null

    /** Tests only; production never reassigns. D-264: a token that arrived while waiting goes to the approval ask. */
    @Volatile var tokenWhileWaiting: (String, LedgerStore) -> Unit = { t, s -> Approval.tokenArrived(t, s) }

    /** D-264 (task 3b): obtain FCM's token for an account waiting for approval (CloudSync's front, through
     *  [Approval.front]). Never in the emulator runs, never while push runs or already waits; no permission is asked
     *  and no device document is written. */
    fun startWaiting(store: LedgerStore) {
        if (Cloud.emulator || running || waiting) return
        waiting = true
        val messaging = runCatching { FirebaseMessaging.getInstance() }.getOrNull() ?: return
        messaging.isAutoInitEnabled = true
        messaging.token.addOnSuccessListener { tokenChanged(it, store) }
    }

    /** Signed in with sync on (CloudSync): FCM starts and its token is saved
     *  for this phone. The emulator runs (`--emulators`, proofs) never reach
     *  FCM. */
    fun start(store: LedgerStore) {
        if (Cloud.emulator) return
        if (running) {
            saveToken(store)
            return
        }
        running = true
        // D-264 (task 3b): approved, the waiting ends here; its token is this phone's token, saved below.
        waiting = false
        waitingToken?.let { token = it }
        waitingToken = null
        // D-235: the token is wanted again, so a delete still owed must not take it.
        if (runCatching { mark(store, DELETE_OWED_KEY) != null }.getOrDefault(false)) {
            runCatching { store.rawKvSet(DELETE_OWED_KEY, ByteArray(0)) }
        }
        val messaging = runCatching { FirebaseMessaging.getInstance() }.getOrNull() ?: return
        messaging.isAutoInitEnabled = true
        messaging.token.addOnSuccessListener { tokenChanged(it, store) }
    }

    /** From the service, or the first fetch: FCM's token for this phone. */
    fun tokenChanged(fcmToken: String, store: LedgerStore) {
        // D-264 (task 3b): waiting for approval, the token is kept here and goes to the approval ask, never to a device
        // document.
        if (!running && waiting) {
            waitingToken = fcmToken
            tokenWhileWaiting(fcmToken, store)
            return
        }
        if (!running) return
        token = fcmToken
        savedFor = null
        saveToken(store)
    }

    /** Sync turned off, or signing out: the token is removed from this phone's
     *  device document (when [inCloud] and still signed in) and deleted at
     *  FCM, so no push reaches this phone for the account. */
    suspend fun stop(store: LedgerStore, inCloud: Boolean) {
        val uid = Account.uid()
        // D-235 (M1): what may exist, not only what this process registered.
        val registeredFor = runCatching { mark(store, REGISTERED_KEY) }.getOrNull()
        val owed = runCatching { mark(store, DELETE_OWED_KEY) != null }.getOrDefault(false)
        val plan = PushCleanup.plan(
            inCloud = inCloud, uid = uid, inMemory = token != null || savedFor != null,
            registeredFor = registeredFor, wasRunning = running || waiting, deleteOwed = owed,
        )
        running = false
        // D-264 (task 3b): a token obtained while waiting is deleted at FCM like any other.
        waiting = false
        waitingToken = null
        token = null
        savedFor = null
        // D-235 (M2): each cloud call is bounded: offline, a Firestore write never completes, and Sign out waited on it.
        if (plan.clearCloud && uid != null) {
            val cleared = Bounded.run(CLOUD_TIMEOUT_MS) { device(uid, store)?.update(CloudProfile.tokenUpdate(null))?.awaitTask() }
            if (cleared) runCatching { store.rawKvSet(REGISTERED_KEY, ByteArray(0)) }
        }
        val messaging = runCatching { FirebaseMessaging.getInstance() }.getOrNull() ?: return
        messaging.isAutoInitEnabled = false
        if (plan.deleteAtFcm) deleteAtFcm(store, messaging)
    }

    /** D-235: deletes this phone's token at FCM (a deleted token reaches no phone, whatever a device document still
     *  says). Marked as owed first, so a delete that cannot finish now is tried again ([settleOwed]). */
    private suspend fun deleteAtFcm(store: LedgerStore, messaging: FirebaseMessaging) {
        if (running) return
        runCatching { store.rawKvSet(DELETE_OWED_KEY, "1".toByteArray(Charsets.UTF_8)) }
        if (Bounded.run(CLOUD_TIMEOUT_MS) { messaging.deleteToken().awaitTask() }) {
            runCatching {
                store.rawKvSet(DELETE_OWED_KEY, ByteArray(0))
                store.rawKvSet(REGISTERED_KEY, ByteArray(0))
            }
        }
    }

    /** D-235: SKIPTI came to the front not signed in with sync on (CloudSync decides): a delete still owed is tried
     *  again. Never in the emulator runs, and never while push runs. */
    fun settleOwed(store: LedgerStore) {
        if (Cloud.emulator || running) return
        scope.launch {
            if (runCatching { mark(store, DELETE_OWED_KEY) == null }.getOrDefault(true)) return@launch
            val messaging = runCatching { FirebaseMessaging.getInstance() }.getOrNull() ?: return@launch
            deleteAtFcm(store, messaging)
        }
    }

    /** A push mark's value, or null when it is not set (an empty value is cleared). */
    private fun mark(store: LedgerStore, key: String): String? =
        store.rawKvGet(key)?.decodeToString()?.takeIf { it.isNotEmpty() }

    private fun device(uid: String, store: LedgerStore): DocumentReference? {
        val id = runCatching { CloudProfile.deviceId(store) }.getOrNull() ?: return null
        return Cloud.db().collection("users").document(uid).collection("devices").document(id)
    }

    /** Writes the token into this phone's device document once per token and
     *  account. Until the document exists (CloudProfile.register) the write
     *  fails, and the next registration retries it. */
    fun saveToken(store: LedgerStore) {
        val t = token ?: return
        val uid = Account.uid() ?: return
        if (!running || savedFor == uid + t) return
        val doc = device(uid, store) ?: return
        scope.launch {
            runCatching { doc.update(CloudProfile.tokenUpdate(t)).awaitTask() }
                .onSuccess {
                    if (token == t) savedFor = uid + t
                    // D-235 (M1): kept in the vault, so a later process that never registers still removes it.
                    runCatching { store.rawKvSet(REGISTERED_KEY, uid.toByteArray(Charsets.UTF_8)) }
                }
        }
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** D-196: the system's prompt has been shown (the step's "Turn on" or the Settings card's); "Not now" is not it. */
    fun asked(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASKED, false)

    /** D-266 fix wave (decision 368): the notifications step has been answered on this phone ([STEP_ASKED]). */
    fun stepAsked(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(STEP_ASKED, false)

    /** Sets each of [keys] ([ASKED], [STEP_ASKED]) in the push preferences. */
    fun mark(context: Context, keys: Set<String>) {
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for (key in keys) edit.putBoolean(key, true)
        edit.apply()
    }

    /** "Group activity": where every SKIPTI push goes (FCM draws background
     *  pushes on it too, named in the manifest). */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, PushCopy.CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    /** A push that arrived while SKIPTI is in front (FCM draws it only when
     *  SKIPTI is not), shown the same way. */
    fun show(
        context: Context, title: String, body: String, target: PushRoute.Target?, invite: Boolean = false,
        device: Boolean = false, group: String? = null,
    ) {
        if (!canPost(context)) return
        ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (target != null) {
            intent.putExtra("kind", "record").putExtra("groupId", target.groupId).putExtra("expense", target.expense)
        } else if (invite) {
            intent.putExtra("kind", "invite")
        } else if (device) {
            intent.putExtra("kind", "device")
        } else if (group != null) {
            intent.putExtra("kind", "group").putExtra("groupId", group)
        }
        val open = PendingIntent.getActivity(
            context, (target?.expense ?: body).hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_skipti)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // A later change to the same expense replaces its notification.
        manager.notify(target?.expense ?: group, 0, notification)
    }
}

/** D-266 (decisions 336, 353): the words of the one-time step after sign-in. The twin of iOS's `NotifyStepCopy`
 *  (Push.swift), which PushTest reads line by line. */
object NotifyStepCopy {
    const val TITLE = "Turn on notifications?"
    const val BODY = "Hear when someone adds, changes or deletes an expense in your groups, and when your account is approved."
    const val TURN_ON = "Turn on notifications"
    const val NOT_NOW = "Not now"
    /** Decisions 365 and 369: true on both phones at every moment. The in-app card is hidden until approval, and an
     *  iPhone shows no Notifications switch in its Settings until the app has asked (seen after "Not now", fix wave), so
     *  the hint names no place. */
    const val HINT = "You can change this later."
}

/** D-266 (decision 336): whether the sign-in flow shows the notifications step. Android 13 (API 33) and later only
 *  (below it the app may post without asking), and only while the phone has not decided: the app cannot post, the
 *  system prompt was never shown ([Push.asked]: the step's "Turn on" or the Settings card) and the step was never
 *  answered ([Push.stepAsked]; fix wave, decision 368). iOS's twin reads the system's `notDetermined` and its own mark. */
object NotifyStep {
    const val FIRST_SDK = 33

    /** The step's answers; Back is "Not now". */
    enum class Answer { TURN_ON, NOT_NOW }

    fun shows(sdk: Int, canPost: Boolean, asked: Boolean, stepAsked: Boolean): Boolean =
        sdk >= FIRST_SDK && !canPost && !asked && !stepAsked

    fun shows(context: Context): Boolean =
        shows(Build.VERSION.SDK_INT, Push.canPost(context), Push.asked(context), Push.stepAsked(context))

    /** Decision 368: the marks an answer writes. Both write the step's own mark; only "Turn on", which shows the system
     *  prompt, writes D-196's [Push.ASKED] (iOS's twin: the system's own status leaves `notDetermined`). */
    fun marks(answer: Answer): Set<String> = when (answer) {
        Answer.TURN_ON -> setOf(Push.ASKED, Push.STEP_ASKED)
        Answer.NOT_NOW -> setOf(Push.STEP_ASKED)
    }
}

/** D-196, made pure in D-266's fix wave (decision 368): what Settings' Notifications card offers while sync is on and
 *  the app may not post. "Turn on notifications" (the system prompt) on Android 13 and later while the app cannot post
 *  and the prompt was never shown ([Push.asked]; the step's "Not now" does not count); else "Open phone settings".
 *  iOS's twin is `NotifyCard` in Push.swift. */
object NotifyCard {
    fun offersTurnOn(sdk: Int, canPost: Boolean, asked: Boolean): Boolean = sdk >= NotifyStep.FIRST_SDK && !canPost && !asked

    fun offersTurnOn(context: Context): Boolean = offersTurnOn(Build.VERSION.SDK_INT, Push.canPost(context), Push.asked(context))
}

/** D-266 (decisions 336, 353): the one-time step between the username step and "You're signed in": the bell, the
 *  title, why, "Turn on notifications" (the system's prompt, then on whatever the answer) and "Not now" (on, and it
 *  counts as asked), and where to change it later. Back is "Not now". iOS's twin is `NotificationsStep` in Push.swift. */
@Composable
fun NotificationsStep(dark: Boolean, onDone: () -> Unit) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onDone() }
    // Fix wave (decision 371): one system prompt however fast Turn on is tapped twice (iOS's `asking`).
    var asking by remember { androidx.compose.runtime.mutableStateOf(false) }
    val scroll = androidx.compose.foundation.rememberScrollState()
    androidx.activity.compose.BackHandler {
        Push.mark(context, NotifyStep.marks(NotifyStep.Answer.NOT_NOW))
        onDone()
    }
    androidx.compose.foundation.layout.BoxWithConstraints(androidx.compose.ui.Modifier.fillMaxSize().auroraBackground(dark)) {
        // Fix wave (decision 371): it scrolls at the largest text sizes, and stays centred while it fits.
        androidx.compose.foundation.layout.Column(
            androidx.compose.ui.Modifier.fillMaxWidth()
                .verticalScroll(scroll)
                .heightIn(min = maxHeight)
                .padding(
                    start = NotifyStepArt.SIDE.dp, end = NotifyStepArt.SIDE.dp,
                    top = BarDecisions.scrollTop(NotifyStepArt.END.toFloat()).dp, bottom = NotifyStepArt.END.dp,
                ),
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp, androidx.compose.ui.Alignment.CenterVertically),
        ) {
            BellTile(dark)
            androidx.compose.material3.Text(
                NotifyStepCopy.TITLE,
                style = Type.display(dark).copy(fontSize = TypeScale.displayName.sp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            androidx.compose.material3.Text(
                NotifyStepCopy.BODY,
                style = Type.bodyDim(dark),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            androidx.compose.foundation.layout.Column(
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
            ) {
                PrimaryAction(NotifyStepCopy.TURN_ON, dark) {
                    if (asking) return@PrimaryAction
                    asking = true
                    Push.mark(context, NotifyStep.marks(NotifyStep.Answer.TURN_ON))
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                SecondaryAction(NotifyStepCopy.NOT_NOW, dark) {
                    Push.mark(context, NotifyStep.marks(NotifyStep.Answer.NOT_NOW))
                    onDone()
                }
            }
            androidx.compose.material3.Text(
                NotifyStepCopy.HINT,
                style = Type.bodyDim(dark).copy(fontSize = TypeScale.detail.sp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        PushedBar("Sign in", onBack = null, scroll = scroll)
    }
}

/** D-266: the step's bell, Lucide `bell` in the accent on the theme's tile (as You's row tiles, at 64 with a 30 glyph:
 *  the mock-up's). Decorative. iOS's twin is `BellTile` in Push.swift. */
@Composable
private fun BellTile(dark: Boolean) {
    val size = NotifyStepArt.TILE
    val kind = TileShape.of(Appearance.theme, person = false)
    val shape = tileShape(kind, size)
    // The whole drawn side is the footprint: Norse's diamond (64 x sqrt 2) keeps its distance from the title.
    androidx.compose.foundation.layout.Box(
        androidx.compose.ui.Modifier.size(tileDrawnSide(kind, size).dp).clearAndSetSemantics {},
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier
                .requiredSize(tileDrawnSide(kind, size).dp)
                .tileEdge(kind, size)
                .clip(shape)
                .background(Tok.accentSoft(dark), shape),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            androidx.compose.material3.Icon(
                TabIcons.Bell, contentDescription = null, tint = Tok.accent(dark),
                modifier = androidx.compose.ui.Modifier.size(NotifyStepArt.GLYPH.dp),
            )
        }
    }
}

/** D-266: the step's tile and glyph sizes (the mock-up's 64 and 30; iOS's `NotifyStepArt`), and its padding (fix wave,
 *  decision 371: the mock-up's 16 at the sides and 22 above and below, on both phones). */
object NotifyStepArt {
    const val TILE = 64
    const val GLYPH = 30
    const val SIDE = 16
    const val END = 22
}

/** D-196: FCM's entry point: a new token, and pushes that arrive while SKIPTI
 *  is in front (FCM draws the others itself, on the "Group activity"
 *  channel, and a tap opens MainActivity with the push's data). */
class SkiptiMessagingService : FirebaseMessagingService() {
    private fun store(): LedgerStore {
        VaultGate.appContextRef = applicationContext
        return LedgerStore(CloudSync.vaultPathOf(applicationContext))
    }

    // D-269 (decision 385): with the vault key bound and not held (the lock is closed, or this cold process never
    // unlocked), nothing here opens the vault: the token waits outside it and is written at the unlock, and an approved
    // push is read by the unlock's front instead.
    private fun waits(): Boolean {
        VaultGate.appContextRef = applicationContext
        return VaultKeys.needsUser(CloudSync.vaultPathOf(applicationContext))
    }

    override fun onNewToken(token: String) {
        LockedPaths.newToken(token, waits(), PendingToken.Prefs(applicationContext)) { Push.tokenChanged(it, store()) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val n = message.notification ?: return
        Push.show(
            applicationContext, n.title ?: "SKIPTI", n.body ?: return,
            PushRoute.target { message.data[it] }, invite = PushRoute.isInvite { message.data[it] },
            device = PushRoute.isDevice { message.data[it] }, group = PushRoute.groupId { message.data[it] },
        )
        // D-264: approval arrived while SKIPTI is in front: read it now (the tap, or the next front event, reads it too).
        if (PushRoute.isApproved { message.data[it] }) LockedPaths.approvedPush(waits()) { Approval.approvedPushArrived(store()) }
    }
}

/** D-196: Settings' notifications card, shown with an account only. */
@Composable
fun NotificationsCard(dark: Boolean, syncOn: Boolean) {
    val context = LocalContext.current
    val manager = remember { context.getSystemService(NotificationManager::class.java) }
    var allowed by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(manager?.areNotificationsEnabled() == true && Push.canPost(context))
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = manager?.areNotificationsEnabled() == true && Push.canPost(context)
    }
    // Back from the phone's settings: read the switch again.
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        allowed = manager?.areNotificationsEnabled() == true && Push.canPost(context)
        onPauseOrDispose {}
    }
    val on = allowed && syncOn
    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.glassCard(dark)) {
        androidx.compose.foundation.layout.Row(
            androidx.compose.ui.Modifier.fillMaxWidth(),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
        ) {
            SectionLabel(PushCopy.TITLE, dark)
            androidx.compose.material3.Text(
                Type.kicker(if (on) PushCopy.ON else PushCopy.OFF),
                style = Type.microLabel(dark).copy(color = if (on) Tok.owing(dark) else Tok.textDim(dark)),
            )
        }
        androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(10.dp))
        androidx.compose.material3.Text(
            when {
                !syncOn -> PushCopy.EXPLAIN_SYNC_OFF
                allowed -> PushCopy.EXPLAIN_ON
                NotifyCard.offersTurnOn(context) -> PushCopy.EXPLAIN_ASK
                else -> PushCopy.EXPLAIN_DENIED
            },
            style = Type.body(dark),
        )
        if (syncOn && !allowed) {
            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(10.dp))
            if (NotifyCard.offersTurnOn(context)) {
                SecondaryAction(PushCopy.TURN_ON, dark) {
                    Push.mark(context, setOf(Push.ASKED))
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } else {
                SecondaryAction(PushCopy.OPEN_SETTINGS, dark) {
                    context.startActivity(
                        Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        }
    }
}

/** D-196: the expense a tapped push named. It may not be on this phone yet
 *  (the push can beat the records), so it waits for sync to bring it in. */
@Composable
fun PushedExpenseScreen(
    vaultPath: String,
    target: PushRoute.Target,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDeleted: (String) -> Unit,
) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    var present by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(vaultPath, target, SyncStatus.revision) {
        if (present) return@LaunchedEffect
        present = kotlinx.coroutines.withContext(Dispatchers.IO) {
            runCatching { LedgerStore(vaultPath).projectedExpenses().expenses.any { it.id == target.expense } }
                .getOrDefault(false)
        }
    }
    // D-217 final fix: opened only by a tapped push, a sheet with Close as on iOS (SkiptiApp.swift), waiting or not.
    if (present) {
        ExpenseDetailScreen(vaultPath, target.expense, onBack, onEdit, onDeleted, closeLabel = BarDecisions.CLOSE_LABEL)
    } else {
        // D-217: iOS's waiting page has no title (the expense's own title comes with the expense).
        SheetPage("", dark, onCancel = onBack, spacing = 12.dp, cancelLabel = BarDecisions.CLOSE_LABEL) {
            androidx.compose.material3.CircularProgressIndicator(color = Tok.accent(dark))
            androidx.compose.material3.Text(PushCopy.FETCHING, style = Type.bodyDim(dark))
        }
    }
}

/** D-235 (Android audit M1): what sign-out or sync off removes, decided from what may exist rather than from this
 *  process's memory. Pure: the JVM tests pin it. */
object PushCleanup {
    data class Plan(val clearCloud: Boolean, val deleteAtFcm: Boolean)

    /** [inCloud]: the account may still write its device document (Settings' sign-out, sync off), and [uid] is the
     *  account signed in. [inMemory]: this process holds a token. [registeredFor]: the account the vault says holds
     *  this phone's token in its device document. [wasRunning]: push ran in this process. [deleteOwed]: a delete at
     *  FCM did not finish before. */
    fun plan(
        inCloud: Boolean,
        uid: String?,
        inMemory: Boolean,
        registeredFor: String?,
        wasRunning: Boolean,
        deleteOwed: Boolean,
    ): Plan = Plan(
        clearCloud = inCloud && uid != null && (inMemory || registeredFor == uid),
        deleteAtFcm = wasRunning || inMemory || registeredFor != null || deleteOwed,
    )
}

/** D-235 (Android audit M2): a cloud call that may never finish (offline, a Firestore write resolves only on the
 *  server's acknowledgement, and Sign out waited on one for good) gets [ms]. True when it finished, false when it
 *  failed or ran out of time. The caller's own cancellation is never swallowed. */
object Bounded {
    suspend fun run(ms: Long, block: suspend () -> Unit): Boolean = try {
        kotlinx.coroutines.withTimeout(ms) { block() }
        true
    } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
        false
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}
