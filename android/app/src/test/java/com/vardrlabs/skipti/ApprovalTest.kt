package com.vardrlabs.skipti

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uniffi.skipti_core.SkiptiKeystore
import uniffi.skipti_core.SkiptiVault

/**
 * D-254 (decisions 228, 229): the approval gate on the phone, the twin of iOS's ApprovalTests, test for test. The
 * decision from (what the phone knew, what the server said), the words (read against iOS's `ApprovalCopy` in
 * Approval.swift), the account hub's four states, the gates (an account not approved pushes, listens, registers and calls
 * nothing; the calls that let a person leave still go), `details.approval`'s mapping, the vault's local-only copy cleared
 * at sign-out, the pending deletion of an account with no profile, and the emulator helper kept to debug builds and the
 * emulators. Goldens are written out by hand, never read back from the implementation.
 */
class ApprovalTest {
    private val uid = "uid-approval-test"
    private val dir = Files.createTempDirectory("approval")

    private fun tempStore(owner: String? = null): LedgerStore {
        val keystore = object : SkiptiKeystore {
            var key: ByteArray? = null
            override fun provision(key: ByteArray) { this.key = key }
            override fun load(): ByteArray? = key
            override fun destroy() { key = null }
        }
        val path = dir.resolve("vault-${System.nanoTime()}.db").toString()
        val store = LedgerStore(path) { SkiptiVault.open(path, keystore) }
        if (owner != null) store.rawKvSet(Account.OWNER_KEY, owner.toByteArray(Charsets.UTF_8))
        return store
    }

    private fun main(name: String) = File("src/main/java/com/vardrlabs/skipti/$name").readText()
    private fun swift(name: String) = File("../../ios/Skipti/App/$name").readText()
    private fun mainSources(): List<Pair<String, String>> =
        AppSources.listFiles { f -> f.name.endsWith(".kt") }!!.sortedBy { it.name }
            .map { it.name to it.readText() }

    /** The text after [from], up to the first [to] after it. */
    private fun slice(text: String, from: String, to: String): String {
        assertTrue("anchor $from", from in text)
        return text.substringAfter(from).substringBefore(to)
    }

    /** Each needle appears in [text], in this order. */
    private fun inOrder(text: String, vararg needles: String) {
        var at = 0
        for (needle in needles) {
            val found = text.indexOf(needle, at)
            if (found < 0) fail("missing, or out of order: $needle")
            at = found + needle.length
        }
    }

    // ---- The decision ----

    /** Every (cached, server) pair, the table written out by hand: the toast only after the phone showed waiting or
     *  denied; approval taken away stops the cloud; no answer changes nothing. */
    @Test
    fun the_decision_for_every_cached_and_server_pair() {
        val u = ApprovalState.UNKNOWN
        val p = ApprovalState.PENDING
        val a = ApprovalState.APPROVED
        val d = ApprovalState.DENIED
        val table = listOf(
            Triple(u, u, ApprovalStep.Nothing), Triple(u, p, ApprovalStep.Keep(p)),
            Triple(u, a, ApprovalStep.Approve(toast = false)), Triple(u, d, ApprovalStep.Keep(d)),
            Triple(p, u, ApprovalStep.Nothing), Triple(p, p, ApprovalStep.Nothing),
            Triple(p, a, ApprovalStep.Approve(toast = true)), Triple(p, d, ApprovalStep.Keep(d)),
            Triple(a, u, ApprovalStep.Nothing), Triple(a, p, ApprovalStep.Withdraw(p)),
            Triple(a, a, ApprovalStep.Nothing), Triple(a, d, ApprovalStep.Withdraw(d)),
            Triple(d, u, ApprovalStep.Nothing), Triple(d, p, ApprovalStep.Keep(p)),
            Triple(d, a, ApprovalStep.Approve(toast = true)), Triple(d, d, ApprovalStep.Nothing),
        )
        assertEquals("every pair", ApprovalState.entries.size * ApprovalState.entries.size, table.size)
        for ((cached, server, want) in table) assertEquals("$cached then $server", want, Approval.decide(cached, server))
    }

    /** The server's words: the three states, and no document or `none` (a deletion marker alone) as pending, as the
     *  server's own gate reads them. Nothing unknown is ever approved. */
    @Test
    fun the_servers_words_read_as_the_server_reads_them() {
        assertEquals(ApprovalState.APPROVED, ApprovalState.server("approved"))
        assertEquals(ApprovalState.DENIED, ApprovalState.server("denied"))
        assertEquals(ApprovalState.PENDING, ApprovalState.server("pending"))
        assertEquals(ApprovalState.PENDING, ApprovalState.server("none"))
        assertEquals(ApprovalState.PENDING, ApprovalState.server(null))
        assertEquals("closed, never approved by accident", ApprovalState.PENDING, ApprovalState.server("APPROVED"))
    }

    // ---- The words ----

    /** The approved words (decision 233), letter for letter, and no em or en dash in any of them. */
    @Test
    fun the_copy_table() {
        assertEquals("Waiting for approval", ApprovalCopy.ACCOUNT_WAITING)
        assertEquals("Not approved", ApprovalCopy.ACCOUNT_DENIED)
        assertEquals("Waiting", ApprovalCopy.SYNC_WAITING_VALUE)
        assertEquals(
            "SKIPTI is in early testing, so new accounts are approved by hand. Your ledger on this phone works as usual. Sync and shared groups start once your account is approved.",
            ApprovalCopy.SYNC_WAITING_BODY,
        )
        assertEquals("Off", ApprovalCopy.SYNC_DENIED_VALUE)
        assertEquals(
            "This account was not approved for sync. Your ledger on this phone works as usual and stays on this phone.",
            ApprovalCopy.SYNC_DENIED_BODY,
        )
        assertEquals(
            "You can join Goa trip once your account is approved. The link works for 7 days, so open it again then.",
            ApprovalCopy.joinWaiting("Goa trip"),
        )
        assertEquals(
            "You can join this group once your account is approved. The link works for 7 days, so open it again then.",
            ApprovalCopy.joinWaiting(null),
        )
        assertEquals("a blank name is no name", ApprovalCopy.joinWaiting(null), ApprovalCopy.joinWaiting("  "))
        assertEquals("This account was not approved, so it cannot join groups.", ApprovalCopy.JOIN_DENIED_BODY)
        assertEquals("Inviting people starts once your account is approved.", ApprovalCopy.INVITE_WAITING)
        assertEquals("This account was not approved, so it cannot invite people.", ApprovalCopy.INVITE_DENIED)
        assertEquals("Your account is approved. Syncing now.", ApprovalCopy.APPROVED_TOAST)
        assertEquals("This account is waiting for approval.", ApprovalCopy.CALL_WAITING)
        assertEquals("This account was not approved.", ApprovalCopy.CALL_DENIED)
        assertEquals("Done", ApprovalCopy.DONE)
        for (line in copyFields().values) assertFalse(line, '—' in line || '–' in line)
        // Where each state shows what: approved and unknown keep today's screens.
        assertEquals("Waiting for approval", ApprovalCopy.accountSummary(ApprovalState.PENDING))
        assertEquals("Not approved", ApprovalCopy.accountSummary(ApprovalState.DENIED))
        assertNull(ApprovalCopy.accountSummary(ApprovalState.APPROVED))
        assertNull(ApprovalCopy.accountSummary(ApprovalState.UNKNOWN))
        assertEquals(ApprovalCopy.INVITE_WAITING, ApprovalCopy.invite(ApprovalState.PENDING))
        assertEquals(ApprovalCopy.INVITE_DENIED, ApprovalCopy.invite(ApprovalState.DENIED))
        assertNull(ApprovalCopy.invite(ApprovalState.APPROVED))
        assertNull(ApprovalCopy.invite(ApprovalState.UNKNOWN))
        assertEquals("Waiting for approval" to ApprovalCopy.joinWaiting("Goa trip"), ApprovalCopy.join(ApprovalState.PENDING, "Goa trip"))
        assertEquals("Not approved" to ApprovalCopy.JOIN_DENIED_BODY, ApprovalCopy.join(ApprovalState.DENIED, "Goa trip"))
        assertNull(ApprovalCopy.join(ApprovalState.APPROVED, null))
        assertNull(ApprovalCopy.join(ApprovalState.UNKNOWN, null))
    }

    /** Every `const val` of [ApprovalCopy], by name. */
    private fun copyFields(): Map<String, String> = ApprovalCopy::class.java.fields
        .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == String::class.java }
        .associate { it.name to it.get(null) as String }

    /** Twin parity: iOS's `ApprovalCopy` table, read out of Approval.swift (one `static let name = "..."` a line), is this
     *  one, name for name (camel case to upper snake) and letter for letter. */
    @Test
    fun the_copy_table_is_ios_own() {
        val table = slice(swift("Approval.swift"), "enum ApprovalCopy {", "\n    static func ")
        val line = Regex("""^    static let ([a-zA-Z]+) = "([^"\\]*)"$""")
        val ios = table.lines().filter { it.startsWith("    static let ") }.associate { l ->
            val m = line.matchEntire(l) ?: error("not one literal on one line: $l")
            m.groupValues[1].replace(Regex("([A-Z])"), "_$1").uppercase() to m.groupValues[2]
        }
        // D-266: + the ask, its hint and the no-mail line.
        assertEquals(18, ios.size)
        assertEquals(ios, copyFields())
        // Not vacuous: one changed letter is seen.
        assertNotEquals(ios + ("DONE" to "Done."), copyFields())
    }

    // ---- D-266 (decisions 341, 353): Ask for approval ----

    private data class Mail(val phone: String, val name: String?, val uid: String, val body: String, val url: String)

    /** The golden table, written out by hand from `.drafts/052/u3/mail_golden.py` (Python's own RFC 3986 quoting, not
     *  this code): both phones, a name and none (null, blank), a mixed-case ending, a name needing percent-encoding
     *  (`&`, `?`, `#`, `+`, a space, an accented letter), an id shorter than six. iOS's ApprovalTests holds the same rows. */
    private val mailGoldens = listOf(
        Mail("iPhone", "Sam Rivera", "kT4pQ8wLzR2vNs7F3a9C", "Hello,\n\nI just signed up for SKIPTI on my iPhone and I'm waiting for approval. My name in the app is Sam Rivera and my account id ends in 7F3a9C.\n\nThank you.", "mailto:skipti@vardrlabs.com?subject=Please%20approve%20my%20SKIPTI%20account&body=Hello%2C%0D%0A%0D%0AI%20just%20signed%20up%20for%20SKIPTI%20on%20my%20iPhone%20and%20I%27m%20waiting%20for%20approval.%20My%20name%20in%20the%20app%20is%20Sam%20Rivera%20and%20my%20account%20id%20ends%20in%207F3a9C.%0D%0A%0D%0AThank%20you."),
        Mail("Android phone", "Sam Rivera", "kT4pQ8wLzR2vNs7F3a9C", "Hello,\n\nI just signed up for SKIPTI on my Android phone and I'm waiting for approval. My name in the app is Sam Rivera and my account id ends in 7F3a9C.\n\nThank you.", "mailto:skipti@vardrlabs.com?subject=Please%20approve%20my%20SKIPTI%20account&body=Hello%2C%0D%0A%0D%0AI%20just%20signed%20up%20for%20SKIPTI%20on%20my%20Android%20phone%20and%20I%27m%20waiting%20for%20approval.%20My%20name%20in%20the%20app%20is%20Sam%20Rivera%20and%20my%20account%20id%20ends%20in%207F3a9C.%0D%0A%0D%0AThank%20you."),
        Mail("iPhone", null, "kT4pQ8wLzR2vNs7F3a9C", "Hello,\n\nI just signed up for SKIPTI on my iPhone and I'm waiting for approval. My account id ends in 7F3a9C.\n\nThank you.", "mailto:skipti@vardrlabs.com?subject=Please%20approve%20my%20SKIPTI%20account&body=Hello%2C%0D%0A%0D%0AI%20just%20signed%20up%20for%20SKIPTI%20on%20my%20iPhone%20and%20I%27m%20waiting%20for%20approval.%20My%20account%20id%20ends%20in%207F3a9C.%0D%0A%0D%0AThank%20you."),
        Mail("Android phone", "   ", "kT4pQ8wLzR2vNs7F3a9C", "Hello,\n\nI just signed up for SKIPTI on my Android phone and I'm waiting for approval. My account id ends in 7F3a9C.\n\nThank you.", "mailto:skipti@vardrlabs.com?subject=Please%20approve%20my%20SKIPTI%20account&body=Hello%2C%0D%0A%0D%0AI%20just%20signed%20up%20for%20SKIPTI%20on%20my%20Android%20phone%20and%20I%27m%20waiting%20for%20approval.%20My%20account%20id%20ends%20in%207F3a9C.%0D%0A%0D%0AThank%20you."),
        Mail("iPhone", "Zoë & Ana? #1 +x", "uSeR0000000000aBcDeF", "Hello,\n\nI just signed up for SKIPTI on my iPhone and I'm waiting for approval. My name in the app is Zoë & Ana? #1 +x and my account id ends in aBcDeF.\n\nThank you.", "mailto:skipti@vardrlabs.com?subject=Please%20approve%20my%20SKIPTI%20account&body=Hello%2C%0D%0A%0D%0AI%20just%20signed%20up%20for%20SKIPTI%20on%20my%20iPhone%20and%20I%27m%20waiting%20for%20approval.%20My%20name%20in%20the%20app%20is%20Zo%C3%AB%20%26%20Ana%3F%20%231%20%2Bx%20and%20my%20account%20id%20ends%20in%20aBcDeF.%0D%0A%0D%0AThank%20you."),
        Mail("Android phone", "Zoë & Ana? #1 +x", "uSeR0000000000aBcDeF", "Hello,\n\nI just signed up for SKIPTI on my Android phone and I'm waiting for approval. My name in the app is Zoë & Ana? #1 +x and my account id ends in aBcDeF.\n\nThank you.", "mailto:skipti@vardrlabs.com?subject=Please%20approve%20my%20SKIPTI%20account&body=Hello%2C%0D%0A%0D%0AI%20just%20signed%20up%20for%20SKIPTI%20on%20my%20Android%20phone%20and%20I%27m%20waiting%20for%20approval.%20My%20name%20in%20the%20app%20is%20Zo%C3%AB%20%26%20Ana%3F%20%231%20%2Bx%20and%20my%20account%20id%20ends%20in%20aBcDeF.%0D%0A%0D%0AThank%20you."),
        Mail("iPhone", "Sam", "abc", "Hello,\n\nI just signed up for SKIPTI on my iPhone and I'm waiting for approval. My name in the app is Sam and my account id ends in abc.\n\nThank you.", "mailto:skipti@vardrlabs.com?subject=Please%20approve%20my%20SKIPTI%20account&body=Hello%2C%0D%0A%0D%0AI%20just%20signed%20up%20for%20SKIPTI%20on%20my%20iPhone%20and%20I%27m%20waiting%20for%20approval.%20My%20name%20in%20the%20app%20is%20Sam%20and%20my%20account%20id%20ends%20in%20abc.%0D%0A%0D%0AThank%20you."),
    )

    @Test
    fun the_approval_email_is_the_golden_table() {
        for (m in mailGoldens) {
            assertEquals(m.toString(), m.body, ApprovalMail.body(m.phone, m.name, m.uid))
            assertEquals(m.toString(), m.url, ApprovalMail.url(m.phone, m.name, m.uid))
        }
        assertEquals("skipti@vardrlabs.com", ApprovalMail.TO)
        assertEquals("Please approve my SKIPTI account", ApprovalMail.SUBJECT)
        assertEquals("Android phone", ApprovalMail.PHONE)
        // The ending is the admin page's `uid.slice(-6)`: the same case, the whole id when shorter.
        assertEquals("7F3a9C", ApprovalMail.ending("kT4pQ8wLzR2vNs7F3a9C"))
        assertEquals("abc", ApprovalMail.ending("abc"))
        // Negatives: a plus is never left as a plus (a mail app reads it as a space), a line break is CRLF, nothing
        // lowercase-hex.
        val url = ApprovalMail.url("iPhone", "a+b", "uid123")
        assertTrue("%2B" in url && "a+b" !in url)
        val lines = url.replace("%0D%0A", "")
        assertTrue("%0D%0A" in url)
        assertFalse("%0A" in lines || "%0D" in lines)
        assertFalse(Regex("%(?![0-9A-F]{2})").containsMatchIn(url))
        assertNotEquals(ApprovalMail.body("iPhone", "Sam", "abcdefgh"), ApprovalMail.body("iPhone", null, "abcdefgh"))
    }

    /** Twin parity: iOS's golden rows (ApprovalTests.swift `mailGoldens`, one row a line) are this table, row for row. */
    @Test
    fun the_email_goldens_are_ios_own() {
        val text = slice(File("../../ios/SkiptiTests/ApprovalTests.swift").readText(), "static let mailGoldens", "\n    ]")
        fun lit(s: String): String? = if (s == "nil") null else s.removeSurrounding("\"").replace("\\n", "\n")
        val row = Regex("""^        \(("[^"]*"), ("[^"]*"|nil), ("[^"]*"), ("[^"]*"), ("[^"]*")\),$""")
        val ios = text.lines().filter { it.startsWith("        (") }.map { l ->
            val g = (row.matchEntire(l) ?: error("not one row on one line: $l")).groupValues
            Mail(lit(g[1])!!, lit(g[2]), lit(g[3])!!, lit(g[4])!!, lit(g[5])!!)
        }
        assertEquals(7, ios.size)
        assertEquals(ios, mailGoldens)
        // Not vacuous: one changed letter is seen.
        assertNotEquals(ios, mailGoldens.mapIndexed { i, m -> if (i == 0) m.copy(name = "Sam rivera") else m })
    }

    /** The button shows only for a signed-in account that waits: never without an account, never once approved, never
     *  when not approved (that account cannot be approved by asking). */
    @Test
    fun ask_for_approval_shows_only_while_waiting() {
        for (state in ApprovalState.entries) {
            assertFalse("no account ($state)", ApprovalAsk.shows(signedIn = false, state = state))
            assertEquals("$state", state == ApprovalState.PENDING, ApprovalAsk.shows(signedIn = true, state = state))
        }
        assertEquals("Ask for approval", ApprovalCopy.ASK)
        assertEquals("Opens your email app with a message to skipti@vardrlabs.com. You can read it before you send it.", ApprovalCopy.ASK_HINT)
        assertEquals(
            "No email app is set up on this phone. Write to skipti@vardrlabs.com and give your account ending 7F3a9C.",
            ApprovalCopy.noMail("kT4pQ8wLzR2vNs7F3a9C"),
        )
        assertTrue("the hint names the address the email goes to", ApprovalMail.TO in ApprovalCopy.ASK_HINT)
    }

    /** Where it is: the waiting Sync card, the join pages' waiting block, Find on SKIPTI's and a group's invite line; the
     *  button draws itself only through [ApprovalAsk.shows]; the mail goes out through ACTION_SENDTO built from the
     *  pure parts (decision 370), and no app taking it shows the no-mail line. */
    @Test
    fun ask_for_approval_sits_where_the_account_waits() {
        val invites = main("Invites.kt")
        val ask = slice(invites, "fun AskForApproval(", "\n}\n")
        assertTrue("if (!ApprovalAsk.shows(Account.isSignedIn(), Approval.state)) return" in ask)
        assertTrue("SecondaryAction(ApprovalCopy.ASK, dark)" in ask)
        assertTrue("CardCaption(ApprovalCopy.ASK_HINT, dark)" in ask)
        assertTrue("noMail = if (ApprovalMailIntent.open(context, name, uid)) null else ApprovalCopy.noMail(uid)" in ask)
        val intent = slice(invites, "internal object ApprovalMailIntent {", "\n}\n")
        inOrder(intent, "Intent(parts.action, android.net.Uri.parse(parts.data))",
            ".putExtra(Intent.EXTRA_EMAIL, parts.to.toTypedArray())", ".putExtra(Intent.EXTRA_SUBJECT, parts.subject)",
            ".putExtra(Intent.EXTRA_TEXT, parts.text)", "context.startActivity(intent(parts(name, uid)))",
            "catch (e: android.content.ActivityNotFoundException)")
        // Package visibility hides the mail apps from a query: no app found is the exception, never a query first.
        assertFalse("resolveActivity" in intent)
        assertFalse("queryIntentActivities" in intent)
        inOrder(slice(invites, "fun ApprovalJoinBlock(", "\n}\n"), "Text(words", "AskForApproval(dark)", "PrimaryAction(ApprovalCopy.DONE")
        inOrder(slice(main("AccountHubScreen.kt"), "private fun ApprovalSyncCard(", "\n}\n"), "Text(body", "AskForApproval(dark, Modifier.padding(top = 10.dp))")
        inOrder(main("People.kt"), "ApprovalCopy.invite(Approval.state)?.let {", "AskForApproval(dark)", "return@PushedPage")
        inOrder(main("GroupScreens.kt"), "CardCaption(inviteLine, dark)", "AskForApproval(dark, Modifier.padding(top = 4.dp))")
        // Nowhere else draws it (the add-person sheet keeps its one line).
        val sites = mainSources().sumOf { (_, text) -> Regex("""AskForApproval\(dark""").findAll(text).count() }
        assertEquals("the declaration, the join block, the Sync card, Find on SKIPTI, a group's invite line", 5, sites)
    }

    /** Fix wave (decision 370): the intent Android's Common intents guide documents for composing an email: ACTION_SENDTO
     *  with the bare `mailto:` (only email apps answer), and the address, subject and body in the standard extras, from
     *  the pure builder's parts. The subject and body are never also in the data (no mail app can show them twice), and
     *  the body keeps plain line breaks (CRLF belongs to the RFC 6068 URL alone). Words re-derived from decision 341. */
    @Test
    fun the_approval_intent_is_the_guides_compose_intent() {
        val p = ApprovalMailIntent.parts("Sam Rivera", "kT4pQ8wLzR2vNs7F3a9C")
        assertEquals("android.intent.action.SENDTO", p.action)
        assertEquals("mailto:", p.data)
        assertEquals(listOf("skipti@vardrlabs.com"), p.to)
        assertEquals("Please approve my SKIPTI account", p.subject)
        assertEquals(
            "Hello,\n\nI just signed up for SKIPTI on my Android phone and I'm waiting for approval. My name in the app is " +
                "Sam Rivera and my account id ends in 7F3a9C.\n\nThank you.",
            p.text,
        )
        assertFalse("nothing but the scheme in the data", '?' in p.data || '@' in p.data)
        assertFalse("plain line breaks in the extra", '\r' in p.text)
        // No name: the shorter sentence, as the URL's body.
        assertEquals(ApprovalMail.body(ApprovalMail.PHONE, null, "abc"), ApprovalMailIntent.parts(null, "abc").text)
        assertTrue("My account id ends in abc." in ApprovalMailIntent.parts("  ", "abc").text)
    }

    // ---- The account hub ----

    /** The four states: no account (whatever the approval says), active (approved, or not heard yet), waiting and not
     *  approved. Sign out and Delete account are there in every signed-in state. */
    @Test
    fun the_account_hub_has_four_states() {
        for (approval in ApprovalState.entries) {
            assertEquals(AccountState.NO_ACCOUNT, accountHubModel(signedIn = false, syncOn = true, approval = approval).state)
        }
        assertEquals(AccountState.ACTIVE, accountHubModel(true, true, ApprovalState.APPROVED).state)
        assertEquals(AccountState.ACTIVE, accountHubModel(true, true, ApprovalState.UNKNOWN).state)
        assertEquals(AccountState.WAITING, accountHubModel(true, true, ApprovalState.PENDING).state)
        assertEquals(AccountState.NOT_APPROVED, accountHubModel(true, true, ApprovalState.DENIED).state)
        for (approval in ApprovalState.entries) {
            val model = accountHubModel(signedIn = true, syncOn = false, approval = approval)
            assertTrue("$approval", model.showsAccountControls)
            assertFalse(model.syncOn)
            val items = SettingsMap.shown(SettingsSection.PROFILE_ACCOUNT, model) + SettingsMap.shown(SettingsSection.SECURITY, model)
            assertTrue("leaving never waits ($approval)", SettingItem.SIGN_OUT in items && SettingItem.DELETE_ACCOUNT in items)
        }
        // The page draws from the model's controls, never from ACTIVE alone (a waiting account keeps Sign out).
        val hub = main("AccountHubScreen.kt")
        assertTrue("val signedIn = model.showsAccountControls" in hub)
        assertFalse("val signedIn = model.state == AccountState.ACTIVE" in hub)
        // Approval arriving while the page is open reads it again.
        assertTrue("LaunchedEffect(RemoteSignOut.signOuts, ProfileState.revision, section, Approval.state) { reload() }" in hub)
    }

    /** You's Account row: the waiting or not approved words stand in for "Google · 1 phone"; otherwise as today. */
    @Test
    fun the_account_row_says_waiting_or_not_approved() {
        fun parts(approval: ApprovalState, signedIn: Boolean = true) = YouRows.parts(
            SettingsSection.PROFILE_ACCOUNT,
            YouRowFacts(signedIn, SignInMethod.Google.rowLabel, 1, AppTheme.AURORA, AppearanceMode.DARK, LockTimeout.ONE_MINUTE, true, "0.5.1", approval),
        )
        assertEquals(listOf("Waiting for approval"), parts(ApprovalState.PENDING))
        assertEquals(listOf("Not approved"), parts(ApprovalState.DENIED))
        assertEquals(listOf(SignInMethod.Google.rowLabel, PhonesCopy.count(1)), parts(ApprovalState.APPROVED))
        assertEquals("not heard yet: as today, no flash", parts(ApprovalState.APPROVED), parts(ApprovalState.UNKNOWN))
        assertEquals(listOf(YouCopy.NO_ACCOUNT), parts(ApprovalState.PENDING, signedIn = false))
        assertTrue("approval = Approval.state," in main("AccountHubScreen.kt"))
    }

    /** The Sync card: Waiting or Off with its words and no switch while the account is not approved; the switch card
     *  otherwise. */
    @Test
    fun the_sync_card_has_no_switch_while_not_approved() {
        val hub = main("AccountHubScreen.kt")
        inOrder(
            hub,
            "SettingItem.SYNC -> if (model.state == AccountState.WAITING) {",
            "ApprovalSyncCard(dark, ApprovalCopy.SYNC_WAITING_VALUE, ApprovalCopy.SYNC_WAITING_BODY, Tok.accent(dark))",
            "} else if (model.state == AccountState.NOT_APPROVED) {",
            "ApprovalSyncCard(dark, ApprovalCopy.SYNC_DENIED_VALUE, ApprovalCopy.SYNC_DENIED_BODY, Tok.textDim(dark))",
            "} else SyncCard(",
        )
        val card = slice(hub, "private fun ApprovalSyncCard(", "\n}\n")
        assertFalse("no switch", "SecondaryAction" in card || "onToggle" in card || "Switch" in card)
    }

    // ---- The gates ----

    /** The third condition: owned AND approved. Every other state is closed. */
    @Test
    fun the_cloud_gate_needs_approval_beside_ownership() {
        assertEquals(uid, Approval.gate(uid, uid, ApprovalState.APPROVED))
        for (state in listOf(ApprovalState.UNKNOWN, ApprovalState.PENDING, ApprovalState.DENIED)) {
            assertNull("$state", Approval.gate(uid, uid, state))
        }
        assertNull("ownership still counts", Approval.gate(uid, "uid-other", ApprovalState.APPROVED))
        assertNull(Approval.gate(null, uid, ApprovalState.APPROVED))
    }

    /** Every path that starts cloud work reads the approval: `ready` (push, listen, sync now), the registration and the
     *  push restart inside `registerPhone`, `registration` (the sign-in and username screens call it), the profile
     *  share's account and the settings funnel; the front event asks and listens, leaving it stops the listener. */
    @Test
    fun every_path_that_starts_cloud_work_reads_the_approval() {
        val sync = main("CloudSync.kt")
        val ready = slice(sync, "private fun ready(): Pair<String, LedgerStore>? {", "\n    }\n")
        inOrder(
            ready,
            "if (CloudGate.owned(uid, Account.storedOwner(store)) == null) return null",
            "if (!Approval.allowsCloud(Approval.cached(store, uid))) return null",
            "syncEnabled(store)",
        )
        val register = slice(sync, "    fun registerPhone(store: LedgerStore, context: Context) {", "\n    }\n")
        inOrder(
            register,
            "if (Approval.gate(uid, Account.storedOwner(store), Approval.cached(store, uid)) == null) return",
            "if (registered == uid) {", "Push.start(store)", "CloudProfile.register(uid, store, version)",
        )
        val registration = slice(sync, "    suspend fun registration(uid: String, store: LedgerStore, appVersion: String): CloudProfile.Outcome {", "\n    }\n")
        inOrder(registration, "if (!Approval.allowsCloud(approval)) {", "return CloudProfile.register(uid, store, appVersion)")
        assertTrue("accountFor(CloudSync.syncEnabled(store), uid, Account.storedOwner(store), Approval.cached(store, uid))" in main("ProfileSync.kt"))
        assertTrue("if (!writesRecord(uid, Account.storedOwner(store), Approval.cached(store, uid)) || !accepts(key, value)) return false" in main("SettingsSync.kt"))
        val active = slice(sync, "    fun appIsActive(active: Boolean) {", "\n    }\n")
        inOrder(
            active, "Approval.front(Account.uid(), LedgerStore(vaultPathOf(context)))", "registerPhone(", "push()", "listen()",
            "stopListening()", "Approval.stopListening()",
        )
    }

    /** The profile is registered nowhere but through the gate: AppRoot's username step and the username step itself
     *  call [CloudSync.registration], never `CloudProfile.register` directly (it would write a profile the rules refuse
     *  an account not approved). */
    @Test
    fun no_direct_registration_bypasses_the_gate() {
        val direct = mainSources().flatMap { (name, text) ->
            text.lines().filter { "CloudProfile.register(" in it && !it.trimStart().startsWith("*") && !it.trimStart().startsWith("//") }
                .map { "$name: ${it.trim()}" }
        }
        assertEquals(
            listOf(
                "CloudSync.kt: CloudProfile.register(uid, store, version).also { if (it is CloudProfile.Outcome.Registered) registered = uid }",
                "CloudSync.kt: return CloudProfile.register(uid, store, appVersion)",
            ),
            direct,
        )
        assertTrue("withContext(Dispatchers.IO) { CloudSync.registration(uid, LedgerStore(vaultPath), version) }" in main("AppRoot.kt"))
        assertTrue("withContext(Dispatchers.IO) { CloudSync.registration(uid, store, version) }" in main("UsernameStep.kt"))
    }

    /** The registration a screen calls refuses, with the waiting or not approved words and no network, until the account
     *  is approved; another account's vault is refused as before. */
    @Test
    fun the_registration_refuses_an_account_not_approved() = runBlocking {
        val store = tempStore(owner = uid)
        assertEquals(CloudProfile.Outcome.Failed(ApprovalCopy.CALL_WAITING), CloudSync.registration(uid, store, "0.5.1"))
        Approval.setCached(store, uid, ApprovalState.PENDING)
        assertEquals(CloudProfile.Outcome.Failed(ApprovalCopy.CALL_WAITING), CloudSync.registration(uid, store, "0.5.1"))
        Approval.setCached(store, uid, ApprovalState.DENIED)
        assertEquals(CloudProfile.Outcome.Failed(ApprovalCopy.CALL_DENIED), CloudSync.registration(uid, store, "0.5.1"))
        val other = tempStore(owner = "uid-other")
        Approval.setCached(other, uid, ApprovalState.APPROVED)
        assertEquals(
            CloudProfile.Outcome.Failed("This phone's ledger belongs to another account."),
            CloudSync.registration(uid, other, "0.5.1"),
        )
    }

    /** `CloudFunctions.callJson`'s own gate: every call but the exempt ones is refused locally until approved, with the
     *  waiting words (pending, or not heard yet) or the not approved ones (denied); the exempt ones always go. Through the
     *  vault's copy, as the call reads it. */
    @Test
    fun the_call_gate_refuses_locally_and_lets_leaving_through() = runBlocking {
        val exempt = listOf("signOutDevice", "signOutEverywhere", "requestDeletion", "cancelDeletion", "requestApproval", "adminApprovals")
        assertEquals("the server's approvals.EXEMPT", exempt.toSet(), Approval.EXEMPT)
        for (state in ApprovalState.entries) for (name in exempt) assertNull("$name $state", Approval.localRefusal(name, state))
        val gated = listOf(
            "createInvite", "peekInvite", "acceptInvite", "findPeople", "setUsername", "setFindable", "inviteUser",
            "inviteKnown", "adoptRemovals", "deleteGroup", "groupRoles", "shareProfile",
        )
        for (name in gated) {
            assertTrue(name, Approval.localRefusal(name, ApprovalState.PENDING) is CloudFunctions.Failure.AwaitingApproval)
            // Fix wave I2: still unknown after asking (no answer) is offline, never the waiting words.
            assertTrue(name, Approval.localRefusal(name, ApprovalState.UNKNOWN) is CloudFunctions.Failure.Offline)
            assertTrue(name, Approval.localRefusal(name, ApprovalState.DENIED) is CloudFunctions.Failure.NotApproved)
            assertNull(name, Approval.localRefusal(name, ApprovalState.APPROVED))
        }
        val store = tempStore(owner = uid)
        val noAnswer: suspend () -> ApprovalState? = { null }
        assertTrue("nothing heard, no answer: offline", CloudFunctions.gate("acceptInvite", uid, store, noAnswer) is CloudFunctions.Failure.Offline)
        assertNull("leaving goes", CloudFunctions.gate("requestDeletion", uid, store, noAnswer))
        assertTrue("no vault: closed", CloudFunctions.gate("acceptInvite", uid, null, noAnswer) is CloudFunctions.Failure.Offline)
        Approval.setCached(store, uid, ApprovalState.DENIED)
        assertTrue(CloudFunctions.gate("acceptInvite", uid, store, noAnswer) is CloudFunctions.Failure.NotApproved)
        Approval.setCached(store, uid, ApprovalState.PENDING)
        assertTrue(CloudFunctions.gate("acceptInvite", uid, store, noAnswer) is CloudFunctions.Failure.AwaitingApproval)
        Approval.setCached(store, uid, ApprovalState.APPROVED)
        assertNull("approved: the call goes", CloudFunctions.gate("acceptInvite", uid, store, noAnswer))
        assertTrue("another account's approval is not this one's", CloudFunctions.gate("acceptInvite", "uid-other", store, noAnswer) is CloudFunctions.Failure.Offline)
    }

    /** Fix wave I2 (the twin of iOS's `callRefusal`, the same inputs): a call gated while nothing was heard yet asks the
     *  server once, bounded, before refusing. Unknown and the server says approved: the call goes; pending or denied:
     *  their words; no answer, or none in time: offline, never the waiting words. A known state and an exempt call ask
     *  nothing. `CloudFunctions.gate` (the call's own gate, and the invite paths' before they put a group in the cloud)
     *  is this, with the vault's copy and the live ask, 5 s. */
    @Test
    fun an_unknown_state_asks_the_server_before_refusing() = runBlocking {
        var asks = 0
        fun answer(state: ApprovalState?): suspend () -> ApprovalState? = { asks++; state }
        suspend fun refusal(cached: ApprovalState, ask: suspend () -> ApprovalState?, name: String = "createInvite") =
            Approval.callRefusal(name, cached, 200, ask)
        assertNull("unknown, the server says approved: the call goes", refusal(ApprovalState.UNKNOWN, answer(ApprovalState.APPROVED)))
        assertTrue("no answer: offline", refusal(ApprovalState.UNKNOWN, answer(ApprovalState.UNKNOWN)) is CloudFunctions.Failure.Offline)
        assertTrue(refusal(ApprovalState.UNKNOWN, answer(null)) is CloudFunctions.Failure.Offline)
        assertTrue(refusal(ApprovalState.UNKNOWN, answer(ApprovalState.PENDING)) is CloudFunctions.Failure.AwaitingApproval)
        assertTrue(refusal(ApprovalState.UNKNOWN, answer(ApprovalState.DENIED)) is CloudFunctions.Failure.NotApproved)
        assertEquals(5, asks)
        val started = System.nanoTime()
        assertTrue("an ask that never answers: offline in time", refusal(ApprovalState.UNKNOWN, { kotlinx.coroutines.awaitCancellation() }) is CloudFunctions.Failure.Offline)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
        assertTrue(refusal(ApprovalState.PENDING, answer(ApprovalState.APPROVED)) is CloudFunctions.Failure.AwaitingApproval)
        assertNull(refusal(ApprovalState.APPROVED, answer(ApprovalState.PENDING)))
        assertNull("exempt: goes", refusal(ApprovalState.UNKNOWN, answer(null), name = "requestDeletion"))
        assertEquals("a known state and an exempt call ask nothing", 5, asks)
        // The live gate: the vault's copy, then the same rule.
        val store = tempStore(owner = uid)
        assertNull(CloudFunctions.gate("acceptInvite", uid, store, answer(ApprovalState.APPROVED)))
        assertTrue(CloudFunctions.gate("acceptInvite", uid, store, answer(ApprovalState.PENDING)) is CloudFunctions.Failure.AwaitingApproval)
        assertEquals(5_000L, Approval.RESOLVE_TIMEOUT_MS)
        val gate = slice(main("Invites.kt"), "    suspend fun gate(", "\n    ): Failure? = ")
        assertTrue(gate, "ask: suspend () -> ApprovalState? = { store?.let { Approval.asking(uid, it).await() } }," in gate)
        assertTrue("Approval.callRefusal(name, store?.let { Approval.cached(it, uid) } ?: ApprovalState.UNKNOWN, Approval.RESOLVE_TIMEOUT_MS, ask)" in main("Invites.kt"))
    }

    /** The gate is the call's first act once signed in: before the ID token and before any request leaves the phone.
     *  The invite paths that write the group to the cloud first (create, inviteUser, inviteKnown) refuse before that. */
    @Test
    fun the_call_gate_comes_before_any_network() {
        val invites = main("Invites.kt")
        val call = slice(invites, "    suspend fun callJson(name: String, data: JsonObject): JsonObject {", "\n    }\n")
        inOrder(
            call, "FirebaseAuth.getInstance().currentUser ?: throw Failure.SignedOut()", "gate(name, user.uid)?.let { throw it }",
            "user.getIdToken(false)", "URL(url(name)).openConnection()",
            // A refusal for approval from the server (a stale copy here) asks again, so the phone hears the real state.
            "decode(reply)", "if (ApprovalCopy.failure(e) != null && name !in Approval.EXEMPT) Approval.askSoon(user.uid)", "throw e",
        )
        val create = slice(invites, "    suspend fun create(store: LedgerStore, group: NamedGroupWire, member: MemberWire): String {", "\n    }\n")
        inOrder(create, "CloudFunctions.gate(\"createInvite\", uid, store)?.let { throw it }", "CloudSync.ensureGroup(")
        val people = main("People.kt")
        inOrder(
            slice(people, "    suspend fun invite(store: LedgerStore, group: NamedGroupWire, member: MemberWire, person: FoundPerson) {", "\n    }\n"),
            "CloudFunctions.gate(\"inviteUser\", uid, store)?.let { throw it }", "CloudSync.ensureGroup(",
        )
        inOrder(
            slice(people, "    suspend fun inviteKnown(", "\n    }\n"),
            "CloudFunctions.gate(\"inviteKnown\", uid, store)?.let { throw it }", "CloudSync.ensureGroup(",
        )
    }

    // ---- details.approval ----

    /** The server's refusal for approval (permission-denied with `details.approval`) is its own failure, and its words
     *  are the waiting or not approved ones, never "not a member" (the same status without the detail still is). */
    @Test
    fun details_approval_maps_to_the_approval_words() {
        fun refusal(details: String?): Throwable? {
            val detail = details?.let { ""","details":{"approval":"$it"}""" } ?: ""
            return runCatching { CloudFunctions.decode("""{"error":{"status":"PERMISSION_DENIED","message":"x"$detail}}""") }.exceptionOrNull()
        }
        assertTrue(refusal("pending") is CloudFunctions.Failure.AwaitingApproval)
        assertTrue(refusal("none") is CloudFunctions.Failure.AwaitingApproval)
        assertTrue(refusal("denied") is CloudFunctions.Failure.NotApproved)
        assertEquals("the detail decides", "PERMISSION_DENIED", (refusal(null) as CloudFunctions.Failure.Refused).status)
        val waiting = refusal("pending")!!
        val denied = refusal("denied")!!
        assertEquals(ApprovalCopy.CALL_WAITING, InviteCopy.failure(waiting))
        assertEquals(ApprovalCopy.CALL_DENIED, InviteCopy.failure(denied))
        assertNotEquals(InviteCopy.NOT_MEMBER, InviteCopy.failure(waiting))
        assertEquals("a real membership refusal", InviteCopy.NOT_MEMBER, InviteCopy.failure(refusal(null)!!))
        assertEquals(ApprovalCopy.CALL_WAITING, People.failure(waiting))
        assertEquals(ApprovalCopy.CALL_DENIED, People.inviteFailure(denied))
        assertEquals(ApprovalCopy.CALL_WAITING, RolesCopy.failure(waiting, person = true))
        assertEquals(UsernameSaveFailure.Message(ApprovalCopy.CALL_WAITING), UsernameSaveFailure.from(waiting))
        assertEquals(UsernameSaveFailure.Message(ApprovalCopy.CALL_DENIED), UsernameSaveFailure.from(denied))
        assertEquals("offline stays offline", UsernameSaveFailure.Message(UsernameCopy.OFFLINE), UsernameSaveFailure.from(CloudFunctions.Failure.Offline()))
        assertFalse("the same call says the same until approved", InviteCopy.canRetry(waiting))
        assertTrue(InviteCopy.canRetry(CloudFunctions.Failure.Offline()))
        assertEquals(ApprovalState.PENDING, ApprovalCopy.state(waiting))
        assertEquals(ApprovalState.DENIED, ApprovalCopy.state(denied))
        assertNull(ApprovalCopy.state(CloudFunctions.Failure.Offline()))
        // The invite page shows a refusal for approval as its own page, with the group's name when known.
        assertEquals("Waiting for approval" to ApprovalCopy.joinWaiting("Goa trip"), JoinFailure.waiting(waiting, "Goa trip"))
        assertEquals("Not approved" to ApprovalCopy.JOIN_DENIED_BODY, JoinFailure.waiting(denied, null))
        assertNull(JoinFailure.waiting(CloudFunctions.Failure.Offline(), "Goa trip"))
    }

    /** Opening an invite while not approved makes no peek call; Join paste shows the same page; a group's invite rows,
     *  Find friends and Add by @username give way to one line. */
    @Test
    fun opening_an_invite_while_waiting_makes_no_call() {
        val invites = main("Invites.kt")
        val join = slice(invites, "fun JoinScreen(vaultPath: String, link: String,", "\n}\n")
        inOrder(
            join, "failure = InviteCopy.NEEDS_ACCOUNT", "ApprovalCopy.join(Approval.state, group = null)?.let {",
            "waiting = it", "return@LaunchedEffect", "Invites.peek(link)",
        )
        inOrder(join, "blocked != null -> ApprovalJoinBlock(blocked.first, blocked.second, dark, onBack)", "failure != null ->")
        val paste = slice(invites, "fun JoinPasteScreen(", "\n}\n")
        inOrder(paste, "if (hasAccount == false) {", "ApprovalCopy.join(Approval.state, group = null)", "ApprovalJoinBlock(", "OutlinedTextField(")
        inOrder(main("GroupScreens.kt"), "val inviteLine = ApprovalCopy.invite(Approval.state)", "CardCaption(inviteLine, dark)", "InviteCopy.invite(member.name)")
        val people = main("People.kt")
        inOrder(slice(people, "fun FindPersonScreen(", "\n}\n"), "ApprovalCopy.invite(Approval.state)?.let {", "return@PushedPage", "OutlinedTextField(")
        val add = slice(people, "    val signedIn = remember { Account.isSignedIn() }", "\n}\n")
        inOrder(add, "val invites = signedIn && ApprovalCopy.invite(Approval.state) == null", "if (signedIn && inviteLine != null) {", "} else if (signedIn) {", "val onSkipti = invites && r.participantId != null")
    }

    // ---- The vault's copy ----

    /** `<uid>:<state>`, for that account only; another account, nothing, or anything malformed reads unknown. */
    @Test
    fun the_cache_belongs_to_its_account() {
        assertEquals("a:b:approved", Approval.encode("a:b", ApprovalState.APPROVED))
        assertEquals("a colon in an id is kept", ApprovalState.APPROVED, Approval.decode("a:b:approved", "a:b"))
        assertEquals(ApprovalState.PENDING, Approval.decode("u1:pending", "u1"))
        assertEquals("another account's state is not this one's", ApprovalState.UNKNOWN, Approval.decode("u1:approved", "u2"))
        assertEquals(ApprovalState.UNKNOWN, Approval.decode("u1:maybe", "u1"))
        assertEquals(ApprovalState.UNKNOWN, Approval.decode("approved", "u1"))
        assertEquals(ApprovalState.UNKNOWN, Approval.decode(null, "u1"))
        assertEquals(ApprovalState.UNKNOWN, Approval.decode("u1:approved", null))
        assertEquals("iOS's key", "account/approval", Approval.CACHE_KEY)
    }

    /** The copy lives in the vault (a kv value, never a record: nothing to sync), and every sign-out clears it. */
    @Test
    fun the_cache_is_local_and_cleared_at_sign_out() {
        val store = tempStore()
        assertEquals(ApprovalState.UNKNOWN, Approval.cached(store, uid))
        Approval.setCached(store, uid, ApprovalState.APPROVED)
        assertEquals(ApprovalState.APPROVED, Approval.cached(store, uid))
        assertEquals(ApprovalState.UNKNOWN, Approval.cached(store, "uid-other"))
        assertEquals(ApprovalState.UNKNOWN, Approval.cached(store, null))
        assertEquals("a local value, never a record", 0, store.allRecords().size)
        Approval.signedOut(store)
        assertEquals("forgotten at sign-out", ApprovalState.UNKNOWN, Approval.cached(store, uid))
        assertEquals(ApprovalState.UNKNOWN, Approval.state)
        // A vault that cannot be read is closed.
        val broken = dir.resolve("broken.db").toFile().apply { writeBytes(ByteArray(4096) { 7 }) }.path
        assertEquals(ApprovalState.UNKNOWN, Approval.cached(LedgerStore(broken) { error("cannot open") }, uid))
        // A session ended with no sign-out here (auth's user gone at the next front event): forgotten too.
        Approval.setCached(store, uid, ApprovalState.PENDING)
        val ended = Approval.sessionEnded
        Approval.sessionEnded = {}
        try {
            Approval.front(null, store)
        } finally {
            Approval.sessionEnded = ended
        }
        assertEquals("forgotten when no one is signed in", ApprovalState.UNKNOWN, Approval.cached(store, uid))
        assertEquals(0, store.rawKvGet(Approval.CACHE_KEY)?.size ?: 0)
        // Every sign-out comes through Account.signOut (sign-out everywhere, a deletion and a remote sign-out too).
        inOrder(slice(main("Account.kt"), "    fun signOut() {", "\n    }\n"), "auth().signOut()", "Approval.signedOut()", "CloudSync.accountSignedOut()")
    }

    /** D-264 fix wave (I1): a session that ended elsewhere (auth's user gone at the next front event, with no sign-out
     *  on this phone) stops push as a sign-out does, once: Firebase is configured at every launch, and FCM's auto-init,
     *  switched on while the account waited, would otherwise let a later launch with no account fetch a token from
     *  Google (GUARANTEES #6). A front with no account and nothing to forget stops nothing. */
    @Test
    fun a_session_ended_elsewhere_stops_push_as_a_sign_out_does() {
        val ended = Approval.sessionEnded
        var stops = 0
        Approval.sessionEnded = { stops += 1 }
        try {
            val store = tempStore(owner = uid)
            Approval.setCached(store, uid, ApprovalState.PENDING)
            Approval.front(null, store)
            assertEquals("push stops when the session ended", 1, stops)
            assertEquals(ApprovalState.UNKNOWN, Approval.cached(store, uid))
            Approval.front(null, store)
            assertEquals("once: the vault has nothing left to forget", 1, stops)
            Approval.front(null, tempStore())
            assertEquals("a phone that never had an account stops nothing", 1, stops)
        } finally {
            Approval.sessionEnded = ended
        }
        // The live stop is the sign-out's own: the listeners down and push stopped (token deleted, auto-init off).
        assertTrue("@Volatile var sessionEnded: () -> Unit = { CloudSync.accountSignedOut() }" in main("Approval.kt"))
        inOrder(slice(main("Approval.kt"), "    fun front(uid: String?, store: LedgerStore) {", "\n        }\n"),
            "if (uid == null) {", "signedOut(store)", "sessionEnded()", "return")
        inOrder(slice(main("CloudSync.kt"), "    fun accountSignedOut() {", "\n    }\n"),
            "stopListening()", "Push.stop(LedgerStore(vaultPathOf(context)), inCloud = false)")
        inOrder(slice(main("Push.kt"), "    suspend fun stop(store: LedgerStore, inCloud: Boolean) {", "\n    }\n"),
            "wasRunning = running || waiting", "messaging.isAutoInitEnabled = false", "if (plan.deleteAtFcm) deleteAtFcm(store, messaging)")
    }

    /** The sign-in asks for approval after the owner is kept and before the cloud starts; the ask sends the name and the
     *  platform; the listener trusts the server only; approval arriving toasts and starts the cloud, approval taken away
     *  stops it. */
    @Test
    fun the_sign_in_asks_before_the_cloud_starts() {
        val signIn = slice(main("Account.kt"), "    suspend fun signIn(", "\n    }\n")
        inOrder(signIn, "keep(incoming, method, store) { signOut() }", "Approval.signedIn(incoming, store)", "CloudSync.appIsActive(true)")
        val approval = main("Approval.kt")
        inOrder(
            slice(approval, "    private suspend fun ask(uid: String, store: LedgerStore): ApprovalState? {", "\n    }\n"),
            "CloudProfile.cloudName(", "payload(name, knownPushToken(), isTestLab(testLabSetting()))", "request(data)",
            "heard(answer, uid, store)", "return answer",
        )
        assertTrue("@Volatile var request: suspend (JsonObject) -> JsonObject = { CloudFunctions.callJson(\"requestApproval\", it) }" in approval)
        val listen = slice(approval, "    fun listen(uid: String, store: LedgerStore) = synchronized(listenLock) {", "\n    }\n")
        assertTrue("if (error != null || snapshot == null || snapshot.metadata.isFromCache) return@addSnapshotListener" in listen)
        assertTrue("Cloud.db().collection(\"approvals\").document(uid)" in listen)
        inOrder(
            slice(approval, "    fun heard(server: ApprovalState, uid: String, store: LedgerStore) {", "\n    }\n"),
            "is ApprovalStep.Approve -> {", "setCached(store, uid, ApprovalState.APPROVED)",
            "if (step.toast) DoneCenter.post(DoneMoments.line(ApprovalCopy.APPROVED_TOAST))", "if (startsCloudNow(step, inFront)) startCloud()",
            "is ApprovalStep.Withdraw -> {", "setCached(store, uid, step.state)", "stopCloud()",
        )
        assertTrue("@Volatile var startCloud: () -> Unit = { CloudSync.appIsActive(true) }" in approval)
        assertTrue("@Volatile var stopCloud: () -> Unit = { CloudSync.approvalWithdrawn() }" in approval)
        inOrder(slice(main("CloudSync.kt"), "    fun approvalWithdrawn() {", "\n    }\n"), "registered = null", "stopListening()", "withdrawnPushStop(LedgerStore(vaultPathOf(context)))")
    }

    // ---- A pending deletion of an account with no profile ----

    /** Fix wave M8 (iOS's `deletionDate(profile:approval:)`, the same inputs as its ApprovalTests): the profile's marker
     *  when there is a profile; with no profile (waiting or not approved), the approval document's, so Keep my account is
     *  offered at the next sign-in within the 7 days. The approval document is read only with no profile. */
    @Test
    fun a_pending_deletion_is_read_from_the_approval_when_there_is_no_profile() = runBlocking {
        val t1 = com.google.firebase.Timestamp(1_800_000_000, 0)
        val t2 = com.google.firebase.Timestamp(1_800_086_400, 0)
        var approvalReads = 0
        suspend fun date(profile: Map<String, Any?>?, approval: Map<String, Any?>?) =
            Phones.deletionDate({ profile }, { approvalReads++; approval })
        assertEquals("a profile's own marker", 1_800_000_000_000L, date(mapOf("deleteAt" to t1), mapOf("deleteAt" to t2)))
        assertNull("a profile decides for itself", date(mapOf("participantId" to "x"), mapOf("deleteAt" to t2)))
        assertEquals("a profile's account reads nothing else", 0, approvalReads)
        assertEquals("no profile: the approval document's marker", 1_800_086_400_000L, date(null, mapOf("state" to "pending", "deleteAt" to t2)))
        assertNull("none asked", date(null, mapOf("state" to "pending")))
        assertNull("no approval document either", date(null, null))
        val card = slice(main("Phones.kt"), "fun DeletionPendingCard(", "\n}\n")
        inOrder(card, "Phones.deletionDate(", "collection(\"users\")", "collection(\"approvals\")")
        assertFalse("one rule: no approval state decides it", "Approval.cached" in card)
    }

    // ---- The emulator helper ----

    /** `EmulatorApproval` approves only in debug builds (release compiles a stub that makes no call) and only against the
     *  emulators; every call to it is in a proof. */
    @Test
    fun the_emulator_helper_is_debug_only_and_emulator_only() = runBlocking {
        val debug = File("src/debug/java/com/vardrlabs/skipti/EmulatorApproval.kt").readText()
        val release = File("src/release/java/com/vardrlabs/skipti/EmulatorApproval.kt").readText()
        val approve = slice(debug, "    suspend fun approve(uid: String): Boolean {", "\n    }\n")
        assertTrue("the emulators only, first", approve.startsWith("\n        if (!Cloud.emulator) return false\n"))
        assertTrue("CloudFunctions.url(\"adminApprovals\")" in approve)
        assertTrue("put(\"sub\", ADMIN)\n            put(\"user_id\", ADMIN)" in debug)
        assertTrue("suspend fun approve(uid: String): Boolean = false" in release)
        for (word in listOf("URL", "http", "Cloud", "admin")) assertFalse("the stub makes no call: $word", word in release.substringAfter("object EmulatorApproval"))
        // src/main alone (what ships): the helper is src/debug's (D-260: mainSources() walks both).
        for (f in AppSources.MAIN.listFiles { f -> f.name.endsWith(".kt") }!!) assertFalse("${f.name} declares the helper", "object EmulatorApproval" in f.readText())
        assertEquals("emulator-admin", EmulatorApproval.ADMIN)
        val token = EmulatorApproval.adminToken().split(".")
        assertEquals(3, token.size)
        assertEquals("unsigned", "", token[2])
        val claims = String(java.util.Base64.getUrlDecoder().decode(token[1]))
        assertTrue(claims, "\"sub\":\"emulator-admin\"" in claims && "\"sign_in_provider\":\"google.com\"" in claims)
        val was = Cloud.emulator
        Cloud.emulator = false
        try {
            assertFalse("not the emulators: nothing", EmulatorApproval.approve(uid))
        } finally {
            Cloud.emulator = was
        }
        // One call in each proof: the four Account proofs and the group-end proof.
        val calls = mainSources().flatMap { (name, text) -> text.lines().filter { "EmulatorApproval.approve(" in it }.map { name } }
        // D-260 (G-13): the four emulator proofs and the group-end proof moved to src/debug.
        assertEquals(listOf("EmulatorProofs.kt", "EmulatorProofs.kt", "EmulatorProofs.kt", "EmulatorProofs.kt", "Proofs.kt"), calls)
        assertTrue("object GroupEndProof" in AppSources.read("Proofs.kt"))
    }

    // ---- The shells fix wave (review-shells.md, triage-shells.md) ----

    /** Fix wave I1 (the twin of iOS's): a username check refused for approval says the approval words, never "Could not
     *  reach SKIPTI's cloud", and Save stays off (it would be refused the same way); offline is still offline. */
    @Test
    fun a_username_check_refused_for_approval_says_so() {
        assertEquals(UsernameStatus.Approval(ApprovalCopy.CALL_WAITING), UsernameStatus.failedCheck(CloudFunctions.Failure.AwaitingApproval()))
        assertEquals(UsernameStatus.Approval(ApprovalCopy.CALL_DENIED), UsernameStatus.failedCheck(CloudFunctions.Failure.NotApproved()))
        assertEquals(UsernameStatus.Offline, UsernameStatus.failedCheck(CloudFunctions.Failure.Offline()))
        assertEquals("goodname", UsernameStatus.canSave(UsernameStatus.Offline, "goodname", null))
        assertNull("save stays off while waiting", UsernameStatus.canSave(UsernameStatus.Approval(ApprovalCopy.CALL_WAITING), "goodname", null))
        assertTrue("is UsernameStatus.Approval -> Text(status.words," in main("UsernameStep.kt"))
    }

    /** Fix wave M2 (iOS cancels at 10 s): the sign-in waits for the ask's answer at most its bound, even when the call
     *  under it cannot be interrupted (the blocking HTTP). The ask runs in Approval's own scope; a second asker joins the
     *  one in flight. */
    @Test
    fun the_sign_in_ask_stops_waiting_at_its_bound() {
        val store = tempStore(owner = uid)
        val who = "uid-never-answers-${System.nanoTime()}"
        val release = CompletableDeferred<Unit>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val was = Approval.request
        Approval.request = {
            calls.incrementAndGet()
            withContext(NonCancellable) { release.await() }
            JsonObject(mapOf("state" to JsonPrimitive("pending")))
        }
        try {
            var answer: ApprovalState? = ApprovalState.APPROVED
            val waiter = Thread { answer = runBlocking { Approval.answerWithin(200, who, store) } }
            waiter.start()
            waiter.join(3_000)
            assertFalse("the wait ends at its bound while the call has not answered", waiter.isAlive)
            assertNull("no answer in time", answer)
            assertSame("a second asker joins the ask in flight", Approval.asking(who, store), Approval.asking(who, store))
            assertEquals("one call", 1, calls.get())
        } finally {
            release.complete(Unit)
            Approval.request = was
        }
        val signedIn = slice(main("Approval.kt"), "    suspend fun signedIn(uid: String, store: LedgerStore) {", "\n    }\n")
        inOrder(signedIn, "load(uid, store)", "answerWithin(ASK_TIMEOUT_MS, uid, store)", "listen(uid, store)")
        assertFalse("never a timeout around the call itself", "Bounded.run(" in signedIn)
        assertEquals(10_000L, Approval.ASK_TIMEOUT_MS)
    }

    /** Fix wave M3 (the twin of iOS's `shown`, the same inputs): while the account waits or was not approved,
     *  Notifications and Find me are not on Profile and account (they do nothing until it is approved); Sign out, the
     *  Sync card, Phones and Delete account stay. Not heard yet and approved: as before. */
    @Test
    fun notifications_and_find_me_wait_for_approval() {
        fun shown(section: SettingsSection, approval: ApprovalState, signedIn: Boolean = true) =
            SettingsMap.shown(section, accountHubModel(signedIn = signedIn, syncOn = true, approval = approval))
        val waiting = listOf(SettingItem.SIGNED_IN_AS, SettingItem.SIGN_OUT, SettingItem.SYNC)
        // D-254 look fix 6 (decision 252): Find me moved up under Sign out (it was last, after Notifications).
        val full = listOf(SettingItem.SIGNED_IN_AS, SettingItem.SIGN_OUT, SettingItem.FIND_ME, SettingItem.SYNC, SettingItem.NOTIFICATIONS)
        assertEquals(setOf(SettingItem.NOTIFICATIONS, SettingItem.FIND_ME), SettingsMap.WAITS_FOR_APPROVAL)
        assertEquals(waiting, shown(SettingsSection.PROFILE_ACCOUNT, ApprovalState.PENDING))
        assertEquals(waiting, shown(SettingsSection.PROFILE_ACCOUNT, ApprovalState.DENIED))
        assertEquals(full, shown(SettingsSection.PROFILE_ACCOUNT, ApprovalState.APPROVED))
        assertEquals("not heard yet: as before", full, shown(SettingsSection.PROFILE_ACCOUNT, ApprovalState.UNKNOWN))
        assertEquals(listOf(SettingItem.SIGN_IN), shown(SettingsSection.PROFILE_ACCOUNT, ApprovalState.PENDING, signedIn = false))
        for (state in ApprovalState.entries) {
            val security = shown(SettingsSection.SECURITY, state)
            assertTrue("$state", SettingItem.PHONES in security && SettingItem.DELETE_ACCOUNT in security)
        }
        // Look fix 6: the page draws the shown items through SettingsMap.cards (it iterated shown(...) directly before).
        assertTrue("SettingsMap.cards(SettingsMap.shown(section, model)).forEachIndexed { index, card ->" in main("AccountHubScreen.kt"))
    }

    /** D-254 look fix 6 (decision 252; iOS's inputs): Profile and account is card 1 = the signed-in row, the sign-out
     *  line and Sign out; card 2 = Find me; then Sync, Notifications. While waiting or not approved Find me (and
     *  Notifications) stay hidden (M3). */
    @Test
    fun profile_and_account_puts_sign_out_and_find_me_first() {
        fun shown(approval: ApprovalState, signedIn: Boolean = true) =
            SettingsMap.shown(SettingsSection.PROFILE_ACCOUNT, accountHubModel(signedIn = signedIn, syncOn = true, approval = approval))
        assertEquals(listOf(SettingItem.SIGNED_IN_AS, SettingItem.SIGN_OUT, SettingItem.FIND_ME, SettingItem.SYNC, SettingItem.NOTIFICATIONS), shown(ApprovalState.APPROVED))
        assertEquals(shown(ApprovalState.APPROVED), shown(ApprovalState.UNKNOWN))
        assertEquals(
            listOf(listOf(SettingItem.SIGNED_IN_AS, SettingItem.SIGN_OUT), listOf(SettingItem.FIND_ME), listOf(SettingItem.SYNC), listOf(SettingItem.NOTIFICATIONS)),
            SettingsMap.cards(shown(ApprovalState.APPROVED)),
        )
        for (state in listOf(ApprovalState.PENDING, ApprovalState.DENIED)) {
            assertEquals("$state", listOf(SettingItem.SIGNED_IN_AS, SettingItem.SIGN_OUT, SettingItem.SYNC), shown(state))
            assertEquals("$state", listOf(listOf(SettingItem.SIGNED_IN_AS, SettingItem.SIGN_OUT), listOf(SettingItem.SYNC)), SettingsMap.cards(shown(state)))
        }
        assertEquals(listOf(listOf(SettingItem.SIGN_IN)), SettingsMap.cards(shown(ApprovalState.APPROVED, signedIn = false)))
        // Negative: Sign out alone (no signed-in row before it) is its own card; the pair only joins in that order.
        assertEquals(listOf(listOf(SettingItem.SIGN_OUT), listOf(SettingItem.SIGNED_IN_AS)), SettingsMap.cards(listOf(SettingItem.SIGN_OUT, SettingItem.SIGNED_IN_AS)))
        assertEquals(listOf(listOf(SettingItem.SIGNED_IN_AS), listOf(SettingItem.SYNC)), SettingsMap.cards(listOf(SettingItem.SIGNED_IN_AS, SettingItem.SYNC)))
        // The card draws the method row, 10 below it the sign-out line and Sign out (iOS's card VStack, spacing 10).
        val page = main("AccountHubScreen.kt")
        val card = slice(page, "                SettingItem.SIGNED_IN_AS -> Card(dark) {", "\n                }\n")
        inOrder(card, "SignInMethodRow(it, dark)", "if (SettingItem.SIGN_OUT in card) {", "Spacer(Modifier.height(10.dp))", "signOutBlock()")
        inOrder(slice(page, "        val signOutBlock: @Composable () -> Unit = {", "\n        }\n"), "AccountSignOut.NOTE", "Spacer(Modifier.height(10.dp))", "SecondaryAction(\"Sign out\", dark)")
    }

    /** D-254 look fix 1 (iOS's inputs): the "Pick your username" card shows on Balance and You only for an account
     *  known to have no username AND approved (until then the check and the save are refused for approval). */
    @Test
    fun the_username_card_waits_for_approval() {
        assertTrue(UsernameState.cardShows(UsernameState.None, ApprovalState.APPROVED))
        for (state in listOf(ApprovalState.PENDING, ApprovalState.DENIED, ApprovalState.UNKNOWN)) {
            assertFalse("$state", UsernameState.cardShows(UsernameState.None, state))
        }
        assertFalse(UsernameState.cardShows(UsernameState.CanChange("ada"), ApprovalState.APPROVED))
        assertFalse(UsernameState.cardShows(UsernameState.Final("ada"), ApprovalState.APPROVED))
        assertFalse("not read yet", UsernameState.cardShows(null, ApprovalState.APPROVED))
        assertTrue("Balance", "if (UsernameState.cardShows(username, Approval.state)) UsernameCard(dark, onPickUsername)" in main("OverviewTab.kt"))
        val you = main("AccountHubScreen.kt")
        assertTrue("You", "val usernameCard = UsernameState.cardShows(usernameState, Approval.state)\n            if (usernameCard) {" in you)
        // Every place that draws the card decides through cardShows (the two above, nowhere else).
        val draws = mainSources().sumOf { (_, t) -> t.split("UsernameCard(dark, onPickUsername)").size - 1 }
        assertEquals("Balance and You only", 2, draws)
    }

    /** D-254 look fix 2 (iOS's `frontRecheck` inputs): a front event while not approved reads `approvals/{uid}` from
     *  the server once, bounded, and hears the answer; approved reads nothing; no answer hears nothing. A read only. */
    @Test
    fun a_front_event_while_not_approved_reads_the_server() = runBlocking {
        var reads = 0
        suspend fun check(state: ApprovalState, read: ApprovalState, ms: Long = 5_000): ApprovalState? =
            Approval.frontRecheck(state, ms) { reads++; read }
        assertNull("approved: nothing read", check(ApprovalState.APPROVED, ApprovalState.DENIED))
        assertEquals(0, reads)
        assertEquals(ApprovalState.APPROVED, check(ApprovalState.PENDING, ApprovalState.APPROVED))
        assertEquals(1, reads)
        assertEquals(ApprovalState.PENDING, check(ApprovalState.PENDING, ApprovalState.PENDING))
        assertEquals(ApprovalState.APPROVED, check(ApprovalState.DENIED, ApprovalState.APPROVED))
        assertEquals(ApprovalState.APPROVED, check(ApprovalState.UNKNOWN, ApprovalState.APPROVED))
        assertNull("no answer: nothing heard", check(ApprovalState.PENDING, ApprovalState.UNKNOWN))
        val started = System.nanoTime()
        val never = Approval.frontRecheck(ApprovalState.PENDING, 200) { CompletableDeferred<ApprovalState>().await() }
        assertNull("a read that never answers is given up at its bound", never)
        assertTrue("bounded", System.nanoTime() - started < 3_000_000_000L)
        // The answer reaches heard: a missed approval starts the cloud (in front), as the listener's event would have.
        val signedInAs = Approval.signedInAs
        val startCloud = Approval.startCloud
        val inFront = Approval.inFront
        var starts = 0
        Approval.signedInAs = { uid }
        Approval.startCloud = { starts++ }
        val store = tempStore(owner = uid)
        try {
            // Nothing heard yet (unknown: no toast to post, which a JVM test cannot), the listener's event missed.
            Approval.inFront = true
            assertEquals(ApprovalState.UNKNOWN, Approval.cached(store, uid))
            Approval.frontRecheck(Approval.cached(store, uid)) { ApprovalState.APPROVED }?.let { Approval.heard(it, uid, store) }
            assertEquals(ApprovalState.APPROVED, Approval.cached(store, uid))
            assertEquals("the cloud starts", 1, starts)
        } finally {
            Approval.signedOut(store)
            Approval.signedInAs = signedInAs
            Approval.startCloud = startCloud
            Approval.inFront = inFront
        }
        val front = slice(main("Approval.kt"), "    fun front(uid: String?, store: LedgerStore) {", "\n    }\n")
        inOrder(
            front, "listen(owned, store)", "if (!allowsCloud(now)) scope.launch {",
            "frontRecheck(now) { serverRead(owned) }?.let { withContext(Dispatchers.Main) { heard(it, owned, store) } }",
            "if (!frontAsks(answered, owned, state)) return", "asking(owned, store)",
        )
        val read = slice(main("CloudSync.kt"), "    suspend fun serverApproval(uid: String): ApprovalState = try {", "\n    }\n")
        assertTrue("from the server", "get(Source.SERVER)" in read)
        assertFalse("never a write", listOf(".set(", ".update(", ".delete(", "callJson").any { it in read })
    }

    /** D-254 look fix 3 (iOS's inputs): saving the person's own name while not approved asks again (requestApproval with
     *  the new name), so the admin page shows it. Once per save; never on a refused name or an unchanged Done. */
    @Test
    fun saving_your_name_while_not_approved_asks_again() {
        for (state in listOf(ApprovalState.PENDING, ApprovalState.DENIED, ApprovalState.UNKNOWN)) assertTrue("$state", Approval.nameAsks(uid, uid, state))
        assertFalse(Approval.nameAsks(uid, uid, ApprovalState.APPROVED))
        assertFalse("signed out", Approval.nameAsks(null, uid, ApprovalState.PENDING))
        assertFalse("not the vault's owner", Approval.nameAsks(uid, "uid-other", ApprovalState.PENDING))
        val keystore = object : SkiptiKeystore {
            var key: ByteArray? = null
            override fun provision(key: ByteArray) { this.key = key }
            override fun load(): ByteArray? = key
            override fun destroy() { key = null }
        }
        val path = dir.resolve("name-${System.nanoTime()}.db").toString()
        val s = LedgerStore(path) { SkiptiVault.open(path, keystore) }
        var asks = 0
        val spy = ProfileSave.Effects(changed = {}, share = {}, ask = { asks++ })
        assertEquals(ProfileSave.NameOutcome.Saved("Ada"), ProfileSave.name("Ada", s, spy))
        assertEquals("a saved name asks once", 1, asks)
        assertTrue(ProfileSave.name("   ", s, spy) is ProfileSave.NameOutcome.Refused)
        assertEquals("a refused name asks nothing", 1, asks)
        assertNull("Done on the saved name writes nothing", ProfileSave.returned("Ada", "Ada", s, spy))
        assertEquals("and asks nothing", 1, asks)
        ProfileSave.answer(PictureAnswer.USE, PictureStage().choose(Avatar.Emoji("\uD83E\uDD8A")), { s }, spy)
        assertEquals("a picture asks nothing", 1, asks)
        val confirm = main("ProfileConfirm.kt")
        assertTrue("live", "ask = { Approval.nameSaved(LedgerStore(vaultPath)) }," in confirm)
        // Every path that saves your own name asks (the proofs, approved emulator accounts, excepted).
        val saves = mainSources().filter { (_, t) -> Regex("""\.setYourName\(""").containsMatchIn(t) }.map { it.first }.toSet()
        assertEquals(
            // D-260 (G-13): the proofs moved to src/debug (EmulatorProofs.kt, Proofs.kt, GroupsProof.kt), which this walk
            // now reads, the store-shots seed (StoreShots.kt, a proof) with them.
            setOf(
                "EmulatorProofs.kt", "GroupScreens.kt", "GroupsProof.kt", "ImportFlow.kt", "ProfileConfirm.kt", "Proofs.kt",
                "StoreShots.kt", "UsernameStep.kt",
            ),
            saves,
        )
        assertEquals("Your name and a new group's name", 2, main("GroupScreens.kt").split("Approval.nameSaved(store)").size - 1)
        assertTrue("Approval.nameSaved(store)" in main("UsernameStep.kt"))
        assertTrue("Approval.nameSaved(store)" in main("ImportFlow.kt"))
        // A fresh ask (never the one in flight, which may carry the old name), only for the owner, only while not approved.
        val saved = slice(main("Approval.kt"), "    fun nameSaved(store: LedgerStore) {", "\n    }\n")
        inOrder(saved, "if (!nameAsks(uid, runCatching { Account.storedOwner(store) }.getOrNull(), cached(store, uid))) return", "askFresh(uid, store)")
        assertFalse("never joins", "asking(" in saved)
        // D-264 task 3b: the fresh ask moved into askFresh (a token arriving while waiting uses it too).
        val fresh = slice(main("Approval.kt"), "    private fun askFresh(uid: String, store: LedgerStore) {", "\n    }\n")
        inOrder(fresh, "before?.join()", "ask(uid, store)")
        assertFalse("never joins", "asking(" in fresh)
    }

    /** Fix wave M4 (the twin of iOS's): approval heard while SKIPTI is not in front is kept, and starts nothing; heard
     *  in front, it starts the cloud. The front event sets the flag before anything else. Approval taken away stops the
     *  cloud wherever it is heard. */
    @Test
    fun approval_heard_out_of_front_starts_nothing_until_the_front() {
        val signedInAs = Approval.signedInAs
        val startCloud = Approval.startCloud
        val stopCloud = Approval.stopCloud
        val inFront = Approval.inFront
        var starts = 0
        var stops = 0
        Approval.signedInAs = { uid }
        Approval.startCloud = { starts++ }
        Approval.stopCloud = { stops++ }
        val store = tempStore(owner = uid)
        try {
            Approval.inFront = false
            Approval.heard(ApprovalState.APPROVED, uid, store)
            assertEquals("kept", ApprovalState.APPROVED, Approval.cached(store, uid))
            assertEquals("out of front: nothing starts", 0, starts)
            val other = tempStore(owner = uid)
            Approval.inFront = true
            Approval.heard(ApprovalState.APPROVED, uid, other)
            assertEquals("in front: the cloud starts", 1, starts)
            Approval.inFront = false
            Approval.heard(ApprovalState.DENIED, uid, other)
            assertEquals("taken away: stopped, in front or not", 1, stops)
        } finally {
            Approval.signedOut(store)
            Approval.signedInAs = signedInAs
            Approval.startCloud = startCloud
            Approval.stopCloud = stopCloud
            Approval.inFront = inFront
        }
        assertTrue(Approval.startsCloudNow(ApprovalStep.Approve(toast = false), inFront = true))
        assertTrue(Approval.startsCloudNow(ApprovalStep.Approve(toast = true), inFront = true))
        assertFalse(Approval.startsCloudNow(ApprovalStep.Approve(toast = true), inFront = false))
        assertFalse(Approval.startsCloudNow(ApprovalStep.Approve(toast = false), inFront = false))
        for (step in listOf(ApprovalStep.Keep(ApprovalState.PENDING), ApprovalStep.Withdraw(ApprovalState.DENIED), ApprovalStep.Nothing)) {
            assertFalse("$step", Approval.startsCloudNow(step, inFront = true))
        }
        inOrder(slice(main("CloudSync.kt"), "    fun appIsActive(active: Boolean) {", "\n    }\n"), "Approval.inFront = active", "if (active) {")
    }

    /** Fix wave M5 (the twin of iOS's): a front event asks at most once per process while the state is unchanged; a
     *  new state, another account or no answer yet asks again; an approved account never asks. The sign-in and a
     *  refusal carrying `details.approval` ask regardless. */
    @Test
    fun a_front_event_asks_once_while_the_state_is_unchanged() {
        val u = uid
        val v = "uid-other"
        assertTrue(Approval.frontAsks(null, u, ApprovalState.PENDING))
        assertFalse("answered in this state already", Approval.frontAsks(u to ApprovalState.PENDING, u, ApprovalState.PENDING))
        assertTrue("the state changed", Approval.frontAsks(u to ApprovalState.PENDING, u, ApprovalState.DENIED))
        assertTrue("another account", Approval.frontAsks(u to ApprovalState.PENDING, v, ApprovalState.PENDING))
        assertFalse("approved never asks", Approval.frontAsks(null, u, ApprovalState.APPROVED))
        assertTrue(Approval.frontAsks(null, u, ApprovalState.UNKNOWN))
        val approval = main("Approval.kt")
        inOrder(slice(approval, "    fun front(uid: String?, store: LedgerStore) {", "\n    }\n"), "listen(owned, store)", "if (!frontAsks(answered, owned, state)) return", "asking(owned, store)")
        inOrder(slice(approval, "    private suspend fun ask(uid: String, store: LedgerStore): ApprovalState? {", "\n    }\n"), "answered = uid to answer", "heard(answer, uid, store)")
        assertTrue("asking(uid, store)" in slice(approval, "    fun askSoon(uid: String) {", "\n    }\n"))
        assertTrue("answered = null" in slice(approval, "    fun signedOut(", "\n    }\n"))
    }

    /** Fix wave (nit, the twin of iOS's): approval taken away clears this phone's push address in the cloud with the
     *  token-only update the rules allow an account not approved (fcmToken removed, lastSeen set, nothing else), and
     *  FCM's token is deleted as before. */
    @Test
    fun approval_taken_away_clears_the_token_with_the_token_only_update() = runBlocking {
        val store = tempStore(owner = uid)
        val stops = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
        CloudSync.withdrawnPushStop(store) { s, inCloud -> assertSame(store, s); stops += inCloud }.join()
        assertEquals("in the cloud too", listOf(true), stops.toList())
        val update = CloudProfile.tokenUpdate(null)
        assertEquals("the token-only update", setOf("fcmToken", "lastSeen"), update.keys)
        assertEquals(com.google.firebase.firestore.FieldValue.delete(), update["fcmToken"])
        assertEquals(
            PushCleanup.Plan(clearCloud = true, deleteAtFcm = true),
            PushCleanup.plan(inCloud = true, uid = uid, inMemory = false, registeredFor = uid, wasRunning = true, deleteOwed = false),
        )
    }

    // ---- D-264: the robot flag, the push token and the approved push ----

    /** D-264 (the twin of iOS's `testTheAskSendsThePushTokenWhenThePhoneHasOne`): requestApproval's data, written out by
     *  hand. The push token only when this phone already has one (blank is none); `testLab: true`, a boolean, only on a
     *  phone whose `firebase.test.lab` reads exactly "true", and the field left out otherwise. */
    @Test
    fun the_ask_sends_the_push_token_and_the_robot_flag() = runBlocking {
        fun obj(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>) = JsonObject(pairs.toMap())
        val android = "platform" to JsonPrimitive("android")
        assertEquals(obj(android), Approval.payload(null, null, false))
        assertEquals(obj(android, "name" to JsonPrimitive("Asha")), Approval.payload("Asha", null, false))
        assertEquals(
            obj(android, "name" to JsonPrimitive("Asha"), "pushToken" to JsonPrimitive("fcm-token-1")),
            Approval.payload("Asha", "fcm-token-1", false),
        )
        for (none in listOf("", "   ")) assertEquals("blank is no token", obj(android), Approval.payload(null, none, false))
        assertEquals(obj(android, "testLab" to JsonPrimitive(true)), Approval.payload(null, null, true))
        assertEquals(
            obj(android, "pushToken" to JsonPrimitive("fcm-token-1"), "testLab" to JsonPrimitive(true)),
            Approval.payload(null, "fcm-token-1", true),
        )
        assertFalse("never a string", Approval.payload(null, null, true)["testLab"]!!.let { it is JsonPrimitive && it.isString })
        assertEquals("firebase.test.lab", Approval.TEST_LAB_SETTING)
        assertTrue(Approval.isTestLab("true"))
        for (person in listOf(null, "", "false", "TRUE", "True", "1", "true ", " true", "yes")) {
            assertFalse("not a robot: $person", Approval.isTestLab(person))
        }
        // The ask sends exactly that, with the token this process holds and the phone's setting.
        val sent = java.util.Collections.synchronizedList(mutableListOf<JsonObject>())
        val request = Approval.request
        val token = Approval.knownPushToken
        val setting = Approval.testLabSetting
        try {
            Approval.request = { sent += it; throw java.io.IOException("offline") }
            Approval.knownPushToken = { "fcm-token-2" }
            Approval.testLabSetting = { "true" }
            assertNull(Approval.answerWithin(5_000, "uid-robot-${System.nanoTime()}", tempStore(owner = uid)))
            Approval.knownPushToken = { null }
            Approval.testLabSetting = { "false" }
            assertNull(Approval.answerWithin(5_000, "uid-person-${System.nanoTime()}", tempStore(owner = uid)))
        } finally {
            Approval.request = request
            Approval.knownPushToken = token
            Approval.testLabSetting = setting
        }
        assertEquals(
            listOf(
                obj(android, "pushToken" to JsonPrimitive("fcm-token-2"), "testLab" to JsonPrimitive(true)),
                obj(android),
            ),
            sent.toList(),
        )
        val approval = main("Approval.kt")
        assertTrue("@Volatile var knownPushToken: () -> String? = { Push.knownToken() }" in approval)
        assertTrue("Settings.System.getString(VaultGate.appContextRef.contentResolver, TEST_LAB_SETTING)" in approval)
        // Never waited for: the token is what Push already holds, never FCM's fetch.
        assertTrue("    fun knownToken(): String? = token ?: waitingToken\n" in main("Push.kt"))
    }

    /** D-264 (the twin of iOS's `testTheApprovedPushNeedsNoGroupAndRoutesNowhere`): "You're approved" carries only its
     *  kind. It opens no expense, group, invitation or phone (a tap opens the main screen), and arriving in front re-reads
     *  the approval. An unknown kind with no group id routes nowhere and reads nothing; nothing crashes. */
    @Test
    fun the_approved_push_needs_no_group_and_routes_nowhere() {
        fun data(vararg pairs: Pair<String, String>): (String) -> String? = { key -> pairs.toMap()[key] }
        val approved = data("kind" to "approved")
        assertTrue(PushRoute.isApproved(approved))
        assertNull(PushRoute.target(approved))
        assertNull(PushRoute.groupId(approved))
        assertFalse(PushRoute.isGroup(approved))
        assertFalse(PushRoute.isInvite(approved))
        assertFalse(PushRoute.isDevice(approved))
        assertNull("a group id beside it opens no group", PushRoute.groupId(data("kind" to "approved", "groupId" to "0".repeat(32))))
        for (other in listOf(data("kind" to "mystery"), data(), data("kind" to "Approved"), data("kind" to "record"), data("kind" to "group"))) {
            assertFalse(PushRoute.isApproved(other))
            assertNull(PushRoute.target(other))
            assertNull(PushRoute.groupId(other))
            assertFalse(PushRoute.isInvite(other) || PushRoute.isDevice(other))
        }
        val service = slice(main("Push.kt"), "    override fun onMessageReceived(message: RemoteMessage) {", "\n    }\n")
        // D-269 (decision 385): the approval is read only when the vault can open (KeyBoundLockTest pins the wait).
        inOrder(service, "Push.show(", "if (PushRoute.isApproved { message.data[it] }) LockedPaths.approvedPush(waits()) { Approval.approvedPushArrived(store()) }")
        // In front, an approved push is drawn like any other, opening MainActivity with no route.
        val show = slice(main("Push.kt"), "    fun show(", "\n    }\n")
        inOrder(show, "Intent(context, MainActivity::class.java)", "if (target != null) {", "} else if (group != null) {", ".setContentTitle(title)", ".setContentText(body)")
    }

    /** D-264: an approved push arriving in front reads the server's word once for the vault's owner while not approved
     *  (the front's bounded read, never a write); approved already, another account or nobody signed in reads nothing. */
    @Test
    fun an_approved_push_reads_the_approval_for_the_owner_only() = runBlocking {
        val signedInAs = Approval.signedInAs
        val serverRead = Approval.serverRead
        val reads = java.util.concurrent.atomic.AtomicInteger()
        var read = CompletableDeferred<Unit>()
        Approval.serverRead = { reads.incrementAndGet(); read.complete(Unit); ApprovalState.UNKNOWN }
        try {
            Approval.signedInAs = { uid }
            val pending = tempStore(owner = uid)
            Approval.setCached(pending, uid, ApprovalState.PENDING)
            Approval.approvedPushArrived(pending)
            assertNotNull("the owner, waiting: read", kotlinx.coroutines.withTimeoutOrNull(5_000) { read.await() })
            assertEquals(1, reads.get())
            val approved = tempStore(owner = uid)
            Approval.setCached(approved, uid, ApprovalState.APPROVED)
            read = CompletableDeferred()
            Approval.approvedPushArrived(approved)
            Approval.signedInAs = { "uid-someone-else" }
            Approval.approvedPushArrived(pending)
            Approval.signedInAs = { null }
            Approval.approvedPushArrived(pending)
            kotlinx.coroutines.delay(300)
            assertEquals("approved, another account, nobody: nothing read", 1, reads.get())
        } finally {
            Approval.signedInAs = signedInAs
            Approval.serverRead = serverRead
        }
        inOrder(
            slice(main("Approval.kt"), "    fun approvedPushArrived(store: LedgerStore? = defaultStore()) {", "\n    }\n"),
            "CloudGate.owned(signedInAs(), runCatching { Account.storedOwner(s) }.getOrNull()) ?: return",
            "val now = cached(s, owned)", "frontRecheck(now) { serverRead(owned) }", "heard(it, owned, s)",
        )
    }

    // ---- D-264 task 3b: a waiting phone obtains a token ----

    /** D-264 task 3b (the twin of iOS's `testAWaitingAccountWantsATokenAndAsksOncePerToken`): waiting or not heard yet
     *  wants a token; approved and denied do not. A token asks again only when it is new, not blank, and still wanted. */
    @Test
    fun a_waiting_account_wants_a_token_and_asks_once_per_token() {
        assertTrue(Approval.tokenWanted(ApprovalState.PENDING))
        assertTrue(Approval.tokenWanted(ApprovalState.UNKNOWN))
        assertFalse(Approval.tokenWanted(ApprovalState.APPROVED))
        assertFalse(Approval.tokenWanted(ApprovalState.DENIED))
        assertTrue(Approval.tokenAsks(ApprovalState.PENDING, "t1", null))
        assertTrue("a new value", Approval.tokenAsks(ApprovalState.PENDING, "t2", "t1"))
        assertTrue(Approval.tokenAsks(ApprovalState.UNKNOWN, "t1", null))
        assertFalse("unchanged", Approval.tokenAsks(ApprovalState.PENDING, "t1", "t1"))
        assertFalse("blank", Approval.tokenAsks(ApprovalState.PENDING, "  ", null))
        assertFalse("approved", Approval.tokenAsks(ApprovalState.APPROVED, "t1", null))
        assertFalse("denied", Approval.tokenAsks(ApprovalState.DENIED, "t1", null))
    }

    /** D-264 task 3b: a token that arrives while the owner waits asks once, carrying it; the same token again, or one
     *  an ask already carried, asks nothing; a new one asks again; approved, another account or nobody signed in ask
     *  nothing. */
    @Test
    fun a_token_that_arrives_while_waiting_asks_once() = runBlocking {
        val signedInAs = Approval.signedInAs
        val request = Approval.request
        val token = Approval.knownPushToken
        val sent = java.util.Collections.synchronizedList(mutableListOf<JsonObject>())
        val a = "tok-a-${System.nanoTime()}"
        val b = "tok-b-${System.nanoTime()}"
        var held: String? = null
        suspend fun asked(n: Int) {
            kotlinx.coroutines.withTimeoutOrNull(5_000) { while (sent.size < n) kotlinx.coroutines.delay(20) }
            kotlinx.coroutines.delay(300)
            assertEquals(n, sent.size)
        }
        val pending = tempStore(owner = uid)
        Approval.signedOut(pending)
        try {
            Approval.signedInAs = { uid }
            Approval.request = { sent += it; throw java.io.IOException("offline") }
            Approval.knownPushToken = { held }
            Approval.setCached(pending, uid, ApprovalState.PENDING)
            // An ask that already carried the token (the front's, the sign-in's): its arrival asks nothing more.
            val c = "tok-c-${System.nanoTime()}"
            held = c
            assertNull(Approval.answerWithin(5_000, uid, pending))
            assertEquals(JsonPrimitive(c), sent[0]["pushToken"])
            Approval.tokenArrived(c, pending)
            asked(1)
            held = a
            Approval.tokenArrived(a, pending)
            asked(2)
            assertEquals(JsonPrimitive(a), sent[1]["pushToken"])
            Approval.tokenArrived(a, pending)
            asked(2)
            held = b
            Approval.tokenArrived(b, pending)
            asked(3)
            assertEquals(JsonPrimitive(b), sent[2]["pushToken"])
            val approved = tempStore(owner = uid)
            Approval.setCached(approved, uid, ApprovalState.APPROVED)
            Approval.tokenArrived("tok-c-${System.nanoTime()}", approved)
            Approval.signedInAs = { "uid-someone-else" }
            Approval.tokenArrived("tok-d-${System.nanoTime()}", pending)
            Approval.signedInAs = { null }
            Approval.tokenArrived("tok-e-${System.nanoTime()}", pending)
            asked(3)
        } finally {
            Approval.signedOut(pending)
            Approval.signedInAs = signedInAs
            Approval.request = request
            Approval.knownPushToken = token
        }
    }

    /** D-264 task 3b (the twin of iOS's `testAWaitingPhoneNeverRegistersItsToken`): the front starts the waiting only
     *  for the vault's owner while a token is wanted (no account: the front returns first); the waiting obtains a token
     *  and hands it to the approval ask, never to a device document; approval's start ends it and keeps the token;
     *  sign-out deletes it at FCM like any other. */
    @Test
    fun a_waiting_phone_never_registers_its_token() {
        val approval = main("Approval.kt")
        inOrder(
            slice(approval, "    fun front(uid: String?, store: LedgerStore) {", "\n    }\n"),
            "if (uid == null) {", "return", "val owned = CloudGate.owned(uid, Account.storedOwner(store)) ?: return",
            "listen(owned, store)", "if (tokenWanted(state)) startWaitingPush(store)",
        )
        inOrder(
            slice(approval, "    @Volatile var startWaitingPush: (LedgerStore) -> Unit = { s ->", "\n    }\n"),
            "if (runCatching { CloudSync.syncEnabled(s) }.getOrDefault(false)) Push.startWaiting(s)",
        )
        assertTrue("tokenSent = null" in slice(approval, "    fun signedOut(", "\n    }\n"))
        val push = main("Push.kt")
        val waiting = slice(push, "    fun startWaiting(store: LedgerStore) {", "\n    }\n")
        inOrder(waiting, "if (Cloud.emulator || running || waiting) return", "waiting = true",
            "messaging.token.addOnSuccessListener { tokenChanged(it, store) }")
        for (never in listOf("saveToken", "device(", "update(", "POST_NOTIFICATIONS", "running = true")) {
            assertFalse("the waiting never $never", never in waiting)
        }
        val changed = slice(push, "    fun tokenChanged(fcmToken: String, store: LedgerStore) {", "\n    }\n")
        val branch = slice(changed, "if (!running && waiting) {", "\n        }\n")
        inOrder(branch, "waitingToken = fcmToken", "tokenWhileWaiting(fcmToken, store)", "return")
        assertFalse("never saved while waiting", "saveToken" in branch)
        inOrder(changed, "if (!running && waiting) {", "if (!running) return", "saveToken(store)")
        assertTrue("@Volatile var tokenWhileWaiting: (String, LedgerStore) -> Unit = { t, s -> Approval.tokenArrived(t, s) }" in push)
        inOrder(slice(push, "    fun start(store: LedgerStore) {", "\n    }\n"), "running = true", "waiting = false",
            "waitingToken?.let { token = it }", "waitingToken = null", "messaging.token.addOnSuccessListener { tokenChanged(it, store) }")
        inOrder(slice(push, "    suspend fun stop(store: LedgerStore, inCloud: Boolean) {", "\n    }\n"),
            "wasRunning = running || waiting", "waiting = false", "waitingToken = null", "if (plan.deleteAtFcm) deleteAtFcm(store, messaging)")
        assertTrue("    fun knownToken(): String? = token ?: waitingToken\n" in push)
    }
}
