package com.vardrlabs.skipti

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.skipti_core.RecordWire
import uniffi.skipti_core.SkiptiKeystore
import uniffi.skipti_core.SkiptiVault
import java.io.File
import java.nio.file.Files

/**
 * D-273 (decisions 270, 317, 405, 406; ADR-0044): App Check in monitoring mode and the per-group record cap with its
 * version gate. iOS's twin is D273Tests.
 */
class D273Test {
    private val dir = Files.createTempDirectory("d273")
    private val device = "d".repeat(32)
    private val group = "e".repeat(32)

    private fun store(name: String): LedgerStore {
        val keystore = object : SkiptiKeystore {
            var key: ByteArray? = null
            override fun provision(key: ByteArray) { this.key = key }
            override fun load(): ByteArray? = key
            override fun destroy() { key = null }
        }
        val path = dir.resolve("$name.db").toString()
        return LedgerStore(path) { SkiptiVault.open(path, keystore) }
    }

    private fun record(counter: UInt, group: String?) =
        RecordWire(1u, 1u, group, 0u, 1_790_000_000_000uL, counter, device, device, byteArrayOf(0, 0, 0, 1), 0u, "{}".toByteArray())

    private fun repo(path: String) = File(System.getProperty("user.dir")).resolve("../../$path").readText()
    private fun main(name: String) = File("src/main/java/com/vardrlabs/skipti/$name").readText()

    // ---- the cap is the rules' own ----

    @Test
    fun the_cap_and_the_counter_are_exactly_the_rules() {
        val rules = repo("firebase/firestore.rules")
        val cap = rules.substringAfter("function recordCap() {\n      return ").substringBefore(";")
        assertEquals(RecordCap.CAP, cap.toInt())
        assertEquals(2000, RecordCap.CAP)
        val quota = rules.substringAfter("function validQuota(groupId) {").substringBefore("\n    }\n")
        val fields = quota.substringAfter("hasOnly([").substringBefore("])").split(",").map { it.trim().trim('\'') }
        assertEquals(RecordCap.FIELDS, fields)
        val most = quota.substringAfter("q.records.size() <= ").substringBefore("\n").trim().toInt()
        assertTrue("a chunk's ids fit the counter's list", RecordCap.CHUNK <= most)
        assertTrue("match /quota/{name} {" in rules)
        assertTrue("name == '${RecordCap.DOCUMENT}'" in rules)
        assertEquals(RecordCap.FIELDS.toSet(), RecordCap.counterData(RecordCap.plan(null, 1), null, listOf("a")).keys)
    }

    // ---- the plan (values re-derived by hand from the rules' arithmetic; iOS's table) ----

    @Test
    fun the_plan_takes_what_the_window_holds_and_asks_for_a_new_window_when_full() {
        val c = RecordCap::Counter
        val cases = listOf(
            Triple(null, 1, RecordCap.Plan(1, 1, true)),
            Triple(null, 99, RecordCap.Plan(99, 99, true)),
            Triple(null, 5000, RecordCap.Plan(2000, 2000, true)),
            Triple(c(10, 5L), 5, RecordCap.Plan(5, 15, false)),
            Triple(c(1995, 5L), 99, RecordCap.Plan(5, 2000, false)),
            Triple(c(1999, 5L), 1, RecordCap.Plan(1, 2000, false)),
            Triple(c(2000, 5L), 3, RecordCap.Plan(3, 3, true)),
            Triple(c(2400, 5L), 1, RecordCap.Plan(1, 1, true)),
            Triple(null, 0, RecordCap.Plan(1, 1, true)),
        )
        for ((counter, want, plan) in cases) assertEquals("$counter want $want", plan, RecordCap.plan(counter, want))
    }

    @Test
    fun only_a_full_counter_inside_its_window_reads_as_the_cap() {
        val start = 1_790_000_000_000L
        val full = RecordCap.Counter(2000, start)
        val fresh = RecordCap.plan(full, 1)
        val edge = start + 86_400_000L + 3_600_000L
        assertTrue(RecordCap.isCapRefusal(full, fresh, start + 60_000))
        assertTrue(RecordCap.isCapRefusal(full, fresh, edge - 1))
        assertFalse("a day and an hour on: a plain refusal", RecordCap.isCapRefusal(full, fresh, edge))
        val room = RecordCap.Counter(10, start)
        assertFalse("room left", RecordCap.isCapRefusal(room, RecordCap.plan(room, 1), start))
        assertFalse("no counter", RecordCap.isCapRefusal(null, RecordCap.plan(null, 1), start))
    }

    @Test
    fun the_counter_is_read_and_written_as_the_rules_want_it() {
        val stamp = Timestamp(1_790_000_000, 123_000_000)
        assertEquals(RecordCap.Counter(12, 1_790_000_000_123), RecordCap.counter(mapOf("n" to 12L, "start" to stamp, "records" to listOf("x"))))
        assertEquals(null, RecordCap.counter(null))
        assertEquals("no n reads as full", RecordCap.Counter(2000, 1_790_000_000_123), RecordCap.counter(mapOf("start" to stamp)))
        val fresh = RecordCap.counterData(RecordCap.Plan(2, 2, true), stamp, listOf("a", "b"))
        assertEquals(2, fresh["n"])
        assertEquals(listOf("a", "b"), fresh["records"])
        assertTrue("a new window starts at the server's time", fresh["start"] is FieldValue)
        val next = RecordCap.counterData(RecordCap.Plan(1, 13, false), stamp, listOf("c"))
        assertEquals("the window's own start, unchanged", stamp, next["start"])
        assertEquals(13, next["n"])
    }

    // ---- what the phone does with the cap ----

    @Test
    fun the_cap_reached_leaves_the_rest_waiting_never_parked() = runBlocking {
        val rs = (0u until 3u).map { record(it, group) }
        val tried = mutableListOf<RecordWire>()
        val r = CloudRecords.oneByOne(
            rs,
            write = { tried += it; if (it === rs[1]) throw RecordCap.Reached() },
            exists = { CloudRecords.Held.NO },
            approval = { ApprovalState.APPROVED },
        )
        assertTrue(r.capped)
        assertFalse(r.stopped)
        assertEquals(listOf(rs[0]), r.uploaded)
        assertTrue("nothing parked", r.refused.isEmpty())
        assertEquals("the record after it is not tried", 2, tried.size)
    }

    @Test
    fun the_capped_groups_and_the_group_order() {
        assertEquals(
            "c has nothing waiting, b went up, d reached it now",
            setOf("a", "d"), RecordCap.nextCapped(setOf("a", "b", "c"), setOf("d"), setOf("b"), setOf("a", "b", "d")),
        )
        assertEquals(emptySet<String>(), RecordCap.nextCapped(emptySet(), emptySet(), emptySet(), setOf("a")))
        val mixed = listOf(record(0u, "g2"), record(1u, null), record(2u, "g1"), record(3u, "g2"))
        assertEquals(listOf("g2", "g1"), RecordCap.groupOrder(mixed))
    }

    @Test
    fun the_capped_set_is_kept_in_the_vault() {
        val s = store("capped")
        assertEquals(emptySet<String>(), RecordCap.capped(s))
        assertFalse(RecordCap.clearCapped(s))
        RecordCap.saveCapped(s, setOf("g1", "g2"))
        assertEquals(setOf("g1", "g2"), RecordCap.capped(s))
        assertTrue(RecordCap.clearCapped(s))
        assertEquals(emptySet<String>(), RecordCap.capped(s))
    }

    @Test
    fun the_version_gate_unparks_a_groups_records_once_and_leaves_personal_ones_parked() {
        val s = store("unpark")
        val inGroup = record(1u, group)
        val personal = record(2u, null)
        assertTrue(s.applyRecord(inGroup))
        assertTrue(s.applyRecord(personal))
        val ids = listOf(CloudRecords.documentId(inGroup), CloudRecords.documentId(personal))
        val now = 1_790_000_000_000L
        CloudRecords.updateParked(s, ids.associateWith { CloudRecords.Retry(1, now) }, emptySet())
        assertTrue(RecordCap.unparkGroupsOnce(s))
        assertEquals("the group's record is unparked, the personal one is not", setOf(ids[1]), CloudRecords.uploadRefused(s))
        assertEquals(setOf(ids[1]), CloudRecords.uploadRetries(s).keys)
        CloudRecords.updateParked(s, mapOf(ids[0] to CloudRecords.Retry(0, now)), emptySet())
        assertFalse("once per install", RecordCap.unparkGroupsOnce(s))
        assertEquals(ids.toSet(), CloudRecords.uploadRefused(s))
    }

    // ---- the push writes every group record counted (source guards) ----

    @Test
    fun the_push_counts_every_group_record_and_batches_only_personal_ones() {
        val sync = main("CloudSync.kt")
        val push = sync.substringAfter("    suspend fun pushAll(").substringBefore("\n    suspend fun countedWrite(")
        assertTrue("val personal = pending.filter { it.groupId == null }" in push)
        assertTrue("collection(uid, null).document(CloudRecords.documentId(record))," in push)
        assertEquals("one plain batch: personal records", 1, push.split("batch.set(").size - 1)
        assertTrue("val took = countedWrite(chunk, groupId, uid, notices)" in push)
        assertTrue("oneByOne(chunk) { record -> countedWrite(listOf(record), groupId, uid, notices) }" in push)
        assertTrue("} catch (_: RecordCap.Reached) {\n                    capped += groupId\n                    continue@groups" in push)
        assertTrue("RecordCap.unparkGroupsOnce(store)" in push)
        val counted = sync.substringAfter("    suspend fun countedWrite(").substringBefore("\n    /** [AliasShare.share]")
        assertTrue("val snapshot = tx.get(quota)" in counted)
        assertTrue("val plan = RecordCap.plan(counter, records.size)" in counted)
        assertTrue("val taken = records.take(plan.take)" in counted)
        assertTrue("tx.set(quota, RecordCap.counterData(" in counted)
        assertTrue("RecordCap.isCapRefusal(seenCounter, plan, System.currentTimeMillis())" in counted)
        assertTrue("return OneByOne(uploaded, written, refused, stopped = false, phone = flag, capped = true)" in sync)
    }

    @Test
    fun the_group_page_says_the_cap_was_reached_in_the_words_of_ios() {
        assertEquals("This group reached its daily limit for changes. Yours are still on this phone and go up later.", OverviewCopy.CAP_REACHED)
        val ios = repo("ios/Skipti/App/OverviewScreen.swift").substringAfter("static let capReached = \"").substringBefore("\"")
        assertEquals(ios, OverviewCopy.CAP_REACHED)
        assertFalse('—' in OverviewCopy.CAP_REACHED || '–' in OverviewCopy.CAP_REACHED)
        val page = main("OverviewTab.kt")
        assertTrue("MovingRows(listOfNotNull(OverviewCopy.CAP_REACHED.takeIf { cappedHere }), key = { \"capped\" })" in page)
        assertTrue("groupId in RecordCap.capped(store)," in page)
    }

    // ---- App Check (monitoring) ----

    @Test
    fun app_check_is_play_integrity_installed_only_when_an_account_attaches_with_refresh_off() {
        // Review I2: configure runs at every launch, account or not, so it installs no App Check.
        val config = main("FirebaseConfig.kt")
        val configure = config.substringAfter("fun configure(context: Context) {").substringBefore("\n    }\n")
        assertTrue("FirebaseApp.initializeApp(context, options)" in configure)
        assertFalse("AppCheck" in configure.substringAfter("FirebaseApp.initializeApp"))
        assertFalse("installAppCheckProviderFactory" in config)
        val check = main("AppCheck.kt")
        assertTrue("fun attach(factory: AppCheckProviderFactory = PlayIntegrityAppCheckProviderFactory.getInstance()) {" in check)
        assertTrue(".installAppCheckProviderFactory(factory, false)" in check)
        assertTrue("if (!installed.compareAndSet(false, true)) return" in check)
        assertTrue("suspend fun token(): String? = if (!isAttached) null else try {" in check)
        // Every install goes through attach, and attach is called only where an account is attached.
        val sites = File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> Regex("AppCheckSetup\\.attach\\(").findAll(f.readText()).map { f.name } }.toList().sorted()
        assertEquals(listOf("Account.kt", "CloudSync.kt", "Invites.kt"), sites)
        File("src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "AppCheck.kt" }.forEach {
            assertFalse("${it.name} installs a provider itself", "installAppCheckProviderFactory" in it.readText())
        }
        val signIn = main("Account.kt").substringAfter("suspend fun signIn(").substringBefore("\n    }\n")
        assertTrue("after the vault keeps the account", signIn.indexOf("AppCheckSetup.attach()") > signIn.indexOf("if (kept != Outcome.SignedIn) return kept"))
        val active = main("CloudSync.kt").substringAfter("fun appIsActive(active: Boolean) {").substringBefore("\n    }\n")
        assertTrue("if (Account.uid() != null) AppCheckSetup.attach()" in active)
        val call = main("Invites.kt").substringAfter("suspend fun callJson(").substringBefore("\n    }\n")
        assertTrue("after the signed-in check", call.indexOf("AppCheckSetup.attach()") > call.indexOf("?: throw Failure.SignedOut()"))
        assertEquals("X-Firebase-AppCheck", AppCheckSetup.HEADER)
        assertTrue("appCheck?.let { connection.setRequestProperty(AppCheckSetup.HEADER, it) }" in call)
        // Nothing attached in a JVM test process: no provider, no token, no call.
        assertFalse(AppCheckSetup.isAttached)
        assertEquals(null, runBlocking { AppCheckSetup.token() })
    }

    @Test
    fun the_debug_provider_is_only_in_debug_builds_against_the_emulators() {
        for (set in listOf("main", "release")) {
            File("src/$set/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach {
                assertFalse("${it.path} names the debug provider", "DebugAppCheckProviderFactory" in it.readText())
                assertFalse("${it.path} installs a provider", set == "release" && "installAppCheckProviderFactory" in it.readText())
            }
        }
        val debugSites = File("src/debug/java").walkTopDown().filter { it.isFile && "DebugAppCheckProviderFactory" in it.readText() }.toList()
        assertEquals(listOf("Proofs.kt"), debugSites.map { it.name })
        val launch = File("src/debug/java/com/vardrlabs/skipti/Proofs.kt").readText()
            .substringAfter("object ProofLaunch {").substringBefore("DebugAppCheckProviderFactory")
        assertTrue("after the emulator gate", "if (!ProofArgs.emulators(launchArgs, debuggable)) return" in launch)
        assertTrue("Cloud.emulator = true" in launch)
        assertTrue("through attach, so the account's later attach keeps it",
            "AppCheckSetup.attach(com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory.getInstance())" in
                File("src/debug/java/com/vardrlabs/skipti/Proofs.kt").readText())
        val gradle = File("build.gradle.kts").readText()
        assertTrue("debugImplementation(\"com.google.firebase:firebase-appcheck-debug\")" in gradle)
        assertTrue("implementation(\"com.google.firebase:firebase-appcheck-playintegrity\")" in gradle)
        assertFalse("implementation(\"com.google.firebase:firebase-appcheck-debug\")" in gradle.replace("debugImplementation(\"com.google.firebase:firebase-appcheck-debug\")", ""))
    }
}
