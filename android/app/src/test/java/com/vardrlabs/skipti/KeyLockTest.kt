package com.vardrlabs.skipti

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uniffi.skipti_core.SkiptiKeystore
import uniffi.skipti_core.StoreException

/**
 * D-269 Task 1 (decisions 384 to 386): the ground for the key-bound lock, with no behaviour change yet. The one keystore
 * seam every vault open and erase goes through ([VaultKeys]), the in-memory key holder that fails closed ([KeyHolder],
 * [HeldKeystore]), and the launch flags' booleans-only mirrors ([LaunchMirror]), driven against the REAL core through the
 * app's JNA bindings. iOS's twin is KeyLockTests.swift.
 */
class KeyLockTest {
    private lateinit var savedPlatform: (String) -> SkiptiKeystore
    private val mirrors = mutableListOf<LaunchMirror>()

    @Before
    fun save() {
        savedPlatform = VaultKeys.platform
    }

    @After
    fun restore() {
        VaultKeys.platform = savedPlatform
        mirrors.forEach { LaunchMirror.detach(it) }
    }

    /** The platform keystore contract in memory, counting what the vault asked of it. */
    private class CountingKeystore : SkiptiKeystore {
        var key: ByteArray? = null
        var loads = 0
        var provisions = 0
        var destroyed = false
        override fun provision(key: ByteArray) { provisions++; this.key = key }
        override fun load(): ByteArray? { loads++; return key }
        override fun destroy() { destroyed = true; key = null }
    }

    private fun tempPath(): String =
        Files.createTempDirectory("keylock").resolve("ledger-vault.db").toString()

    /** Puts [keystore] behind every open of the vault at [path] only; every other vault keeps the provider it had
     *  (routes stack: the latest for a path wins; @After puts the original back). */
    private fun route(path: String, keystore: SkiptiKeystore) {
        val previous = VaultKeys.platform
        VaultKeys.platform = { if (it == path) keystore else previous(it) }
    }

    private val main = File("src/main/java/com/vardrlabs/skipti")
    private fun sources(): List<Pair<String, String>> =
        main.listFiles { f -> f.name.endsWith(".kt") }!!.sortedBy { it.name }.map { it.name to it.readText() }

    private fun count(needle: String, text: String) = text.split(needle).size - 1

    // The seam

    /** No app file makes its own Android keystore or opens the vault past the gate: every open asks [VaultGate.open]
     *  (which asks [VaultKeys.forOpen]), every erase [VaultKeys.forErase]. A new direct open fails here; a new open
     *  through the seam changes the pinned count on purpose. */
    @Test
    fun every_vault_open_goes_through_the_one_seam() {
        val made = mutableMapOf<String, Int>()
        val raw = mutableMapOf<String, Int>()
        var opens = 0
        var erases = 0
        for ((name, text) in sources()) {
            val n = count("AndroidKeystore(", text) - count("class AndroidKeystore(", text)
            if (n > 0) made[name] = n
            val r = count("SkiptiVault.open(", text)
            if (r > 0) raw[name] = r
            opens += count("VaultGate.open(", text)
            erases += count("VaultKeys.forErase(", text)
        }
        assertEquals("the Android keystore is made in VaultKeys alone", mapOf("VaultKeys.kt" to 1), made)
        assertEquals("the vault opens only inside VaultGate", mapOf("VaultGate.kt" to 1), raw)
        assertEquals("LedgerStore's default open is the app's only gate call", 1, opens)
        assertEquals("the deliberate erase and the recovery erase", 2, erases)
        val gate = File(main, "VaultGate.kt").readText()
        assertTrue("val keystore = VaultKeys.forOpen(path)\n        return synchronized(lock) { SkiptiVault.open(path, keystore) }" in gate)
        assertTrue("private val openVault: () -> SkiptiVault = { VaultGate.open(path) }," in File(main, "LedgerStore.kt").readText())
    }

    /** A fake behind the seam answers LedgerStore's DEFAULT open (no test lambda): kv, expenses, self, and the erase.
     *  The fake provisions the key, so an empty one cannot open the vault (the seam's keystore is the one in use). */
    @Test
    fun a_fake_keystore_reaches_every_open_path() {
        val path = tempPath()
        val fake = CountingKeystore()
        route(path, fake)
        val store = LedgerStore(path)

        store.rawKvSet("probe/a", byteArrayOf(7))
        assertEquals("the first open provisions through the fake", 1, fake.provisions)
        assertArrayEquals(byteArrayOf(7), store.rawKvGet("probe/a"))
        assertEquals(emptyList<ExpenseDTO>(), store.loadExpenses())
        store.ensureSelf()
        assertTrue("every open loaded its key from the fake: ${fake.loads}", fake.loads >= 4)
        assertEquals("and only the first provisioned", 1, fake.provisions)

        route(path, CountingKeystore())
        try {
            store.rawKvGet("probe/a")
            fail("an empty keystore opened a vault another key made")
        } catch (e: StoreException.WrongKey) {
        }

        route(path, fake)
        LedgerErase.erase(path, VaultKeys.forErase(path))
        assertTrue(fake.destroyed)
        assertFalse(File(path).exists())
    }

    @Test
    fun routing_one_vault_leaves_every_other_on_its_provider() {
        val mine = tempPath()
        val other = tempPath()
        val fake = CountingKeystore()
        val otherFake = CountingKeystore()
        VaultKeys.platform = { if (it == other) otherFake else CountingKeystore() }
        route(mine, fake)
        LedgerStore(other).rawKvSet("probe/b", byteArrayOf(1))
        assertEquals(1, otherFake.provisions)
        assertEquals("the other vault never reached my fake", 0, fake.provisions)
    }

    // The key holder

    private val sampleKey = ByteArray(32) { (it * 7 + 3).toByte() }

    @Test
    fun the_holder_holds_reads_and_zeroes() {
        val holder = KeyHolder()
        assertFalse(holder.isHeld)
        holder.put(sampleKey)
        assertTrue(holder.isHeld)
        assertArrayEquals(sampleKey, holder.read())
        assertArrayEquals("a read never consumes the key", sampleKey, holder.read())
        assertArrayEquals(sampleKey, holder.storageSnapshot())
        // A read hands out a copy: changing it leaves the held key alone.
        holder.read().fill(9)
        assertArrayEquals(sampleKey, holder.read())

        holder.zero()
        assertFalse(holder.isHeld)
        assertArrayEquals("zero overwrote the bytes in place", ByteArray(32), holder.storageSnapshot())
        holder.zero()
        assertFalse("idempotent", holder.isHeld)
        assertArrayEquals(ByteArray(32), holder.storageSnapshot())
        holder.put(sampleKey)
        assertArrayEquals("a new unlock fills it again", sampleKey, holder.read())
    }

    /** Fails closed: an empty or zeroed holder throws, never an empty key, never null. */
    @Test
    fun an_empty_or_zeroed_holder_fails_closed() {
        val holder = KeyHolder()
        assertNotHeld { holder.read() }
        holder.put(sampleKey)
        holder.zero()
        assertNotHeld { holder.read() }
        for (bad in listOf(ByteArray(31) { 1 }, ByteArray(0))) {
            try {
                holder.put(bad)
                fail("a key of ${bad.size} bytes was held")
            } catch (e: StoreException.Keystore) {
                assertEquals(KeyHolder.WRONG_LENGTH, e.v1)
            }
        }
        assertFalse(holder.isHeld)
        holder.put(sampleKey)
        try {
            holder.put(ByteArray(33) { 1 })
            fail("a key of 33 bytes was held")
        } catch (_: StoreException.Keystore) {
        }
        assertArrayEquals("a refused put keeps the held key", sampleKey, holder.read())
    }

    private fun assertNotHeld(block: () -> Unit) {
        try {
            block()
            fail("an empty holder answered")
        } catch (e: StoreException.Keystore) {
            assertTrue(e.v1, KeyHolder.NOT_HELD in e.v1)
        }
    }

    @Test
    fun the_wipe_overwrites_the_buffer_itself() {
        val buffer = byteArrayOf(9, 8, 7, 6, 5)
        KeyHolder.wipe(buffer)
        assertArrayEquals(ByteArray(5), buffer)
    }

    @Test
    fun the_held_keystore_never_provisions_and_destroy_zeroes() {
        val holder = KeyHolder()
        val held = HeldKeystore(holder)
        try {
            held.provision(sampleKey)
            fail("a held keystore provisioned")
        } catch (e: StoreException.Keystore) {
            assertEquals(HeldKeystore.REFUSES_PROVISION, e.v1)
        }
        assertFalse("a refused provision holds nothing", holder.isHeld)
        assertNotHeld { held.load() }
        holder.put(sampleKey)
        assertArrayEquals(sampleKey, held.load())
        held.destroy()
        assertFalse(holder.isHeld)
        assertArrayEquals(ByteArray(32), holder.storageSnapshot())
    }

    /** The whole loop: a vault keyed by the platform opens from the holder while it holds the key; once zeroed, every
     *  open throws, the vault file is untouched (never re-keyed), and a read never comes back empty. */
    @Test
    fun a_zeroed_holder_makes_every_open_fail_closed() {
        val path = tempPath()
        val platform = CountingKeystore()
        route(path, platform)
        val store = LedgerStore(path)
        store.rawKvSet("probe/c", byteArrayOf(5))
        val key = platform.key!!

        val holder = KeyHolder()
        holder.put(key)
        route(path, HeldKeystore(holder))
        assertArrayEquals("the held key opens the vault", byteArrayOf(5), store.rawKvGet("probe/c"))

        holder.zero()
        val before = File(path).readBytes()
        assertNotHeld { VaultGate.open(path) }
        assertNotHeld { store.rawKvGet("probe/c") }
        assertNotHeld { store.loadExpenses() }
        assertNotHeld { store.rawKvSet("probe/c", byteArrayOf(6)) }
        assertArrayEquals("nothing was written or re-keyed", before, File(path).readBytes())

        route(path, platform)
        assertArrayEquals("the platform keystore still opens it", byteArrayOf(5), store.rawKvGet("probe/c"))
    }

    // The launch flags' mirrors

    /** In-memory booleans, as SharedPreferences holds them. */
    private class MapStore : LaunchMirror.Store {
        val map = mutableMapOf<String, Any>()
        override fun get(key: String): Boolean? = map[key] as Boolean?
        override fun put(key: String, value: Boolean) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    private fun mirror(path: String): LaunchMirror =
        LaunchMirror(MapStore(), path).also { LaunchMirror.attach(it); mirrors += it }

    /** The flags mirrored include every vault read the launch makes before the lock decides. */
    @Test
    fun the_mirrored_flags_cover_the_launch_reads_before_the_lock() {
        val root = File(main, "AppRoot.kt").readText()
        assertTrue("VaultRecovery.launch(LAUNCHED_KEY, firstLaunch = { WelcomeGate.mark(it) }) { LedgerStore(vaultPath) }" in root)
        assertTrue("WelcomeGate.atLaunch(opened.launchedBefore) { WelcomeGate.pending(LedgerStore(vaultPath)) }" in root)
        assertEquals(
            setOf("app/launched", "account/firebase-uid", "welcome/pending", "push/delete-owed"),
            LaunchFlag.entries.map { it.vaultKey }.toSet(),
        )
    }

    @Test
    fun the_launched_and_welcome_mirrors_follow_the_vault() {
        val path = tempPath()
        route(path, CountingKeystore())
        val mirror = mirror(path)
        assertNull(mirror.read(LaunchFlag.LAUNCHED_BEFORE))
        assertNull(mirror.read(LaunchFlag.WELCOME_PENDING))

        val first = VaultRecovery.launch(LAUNCHED_KEY, firstLaunch = { WelcomeGate.mark(it) }) { LedgerStore(path) }
        assertEquals(VaultRecovery.Launch.Opened(false), first)
        assertEquals("the first launch's mark", true, mirror.read(LaunchFlag.LAUNCHED_BEFORE))
        assertEquals("the first launch marks the welcome", true, mirror.read(LaunchFlag.WELCOME_PENDING))
        val next = VaultRecovery.launch(LAUNCHED_KEY, firstLaunch = { WelcomeGate.mark(it) }) { LedgerStore(path) }
        assertEquals(VaultRecovery.Launch.Opened(true), next)

        WelcomeGate.clear(LedgerStore(path))
        assertEquals("closing first run clears it", false, mirror.read(LaunchFlag.WELCOME_PENDING))
        WelcomeGate.mark(LedgerStore(path))
        assertEquals(true, mirror.read(LaunchFlag.WELCOME_PENDING))
    }

    @Test
    fun the_account_and_delete_owed_mirrors_follow_the_vault() {
        val path = tempPath()
        route(path, CountingKeystore())
        val store = LedgerStore(path)
        val mirror = mirror(path)
        store.rawKvSet(Account.OWNER_KEY, "uid-tim".toByteArray(Charsets.UTF_8))
        assertEquals(true, mirror.read(LaunchFlag.HAS_ACCOUNT))
        assertEquals("uid-tim", Account.storedOwner(store))
        store.rawKvSet(Push.DELETE_OWED_KEY, "1".toByteArray(Charsets.UTF_8))
        assertEquals(true, mirror.read(LaunchFlag.DELETE_OWED))
        // A sign-out's delete settles: the mark is cleared, so is its mirror; the owner stays (D-168), so does its mirror.
        store.rawKvSet(Push.DELETE_OWED_KEY, ByteArray(0))
        assertEquals(false, mirror.read(LaunchFlag.DELETE_OWED))
        assertEquals(true, mirror.read(LaunchFlag.HAS_ACCOUNT))
        store.rawKvSet(Account.OWNER_KEY, ByteArray(0))
        assertEquals(false, mirror.read(LaunchFlag.HAS_ACCOUNT))
    }

    /** The erase forgets every mirror (absent, as on a new install), and the mirror holds booleans only. */
    @Test
    fun the_erase_forgets_every_mirror_and_the_mirror_holds_booleans_only() {
        val path = tempPath()
        route(path, CountingKeystore())
        val store = LedgerStore(path)
        val mirror = mirror(path)
        VaultRecovery.launch(LAUNCHED_KEY, firstLaunch = { WelcomeGate.mark(it) }) { store }
        store.rawKvSet(Account.OWNER_KEY, "uid-tim".toByteArray(Charsets.UTF_8))
        store.rawKvSet(Push.DELETE_OWED_KEY, "1".toByteArray(Charsets.UTF_8))
        val written = (mirror.store as MapStore).map
        assertEquals(LaunchFlag.entries.map { it.prefKey }.toSet(), written.keys)
        for ((name, value) in written) {
            assertTrue("$name is a boolean", value is Boolean)
            assertFalse("no vault value leaves the vault", "uid" in value.toString())
        }

        LedgerErase.erase(path, VaultKeys.forErase(path))
        for (flag in LaunchFlag.entries) assertNull("$flag forgotten with the vault", mirror.read(flag))
    }

    /** Negatives: a vault write that failed never moves the mirror, and another vault's writes never touch it. */
    @Test
    fun a_failed_write_or_another_vault_never_moves_the_mirror() {
        val path = tempPath()
        route(path, CountingKeystore())
        val store = LedgerStore(path)
        val mirror = mirror(path)
        store.rawKvSet(Push.DELETE_OWED_KEY, "1".toByteArray(Charsets.UTF_8))

        route(path, HeldKeystore(KeyHolder()))
        assertNotHeld { store.rawKvSet(Push.DELETE_OWED_KEY, ByteArray(0)) }
        assertEquals("the vault still owes the delete, so does the mirror", true, mirror.read(LaunchFlag.DELETE_OWED))

        val other = tempPath()
        route(other, CountingKeystore())
        LedgerStore(other).rawKvSet(Push.DELETE_OWED_KEY, ByteArray(0))
        LedgerStore(other).rawKvSet(Account.OWNER_KEY, "uid-ada".toByteArray(Charsets.UTF_8))
        assertEquals(true, mirror.read(LaunchFlag.DELETE_OWED))
        assertNull(mirror.read(LaunchFlag.HAS_ACCOUNT))
    }

    /** No app file writes a mirrored key past [LedgerStore.rawKvSet] (where the mirror follows): each key's literal is
     *  written once in code (its constant), and no direct `vault.kvSet` names one. */
    @Test
    fun every_mirrored_key_is_written_only_where_the_mirror_follows() {
        val all = sources()
        val code = all.flatMap { (_, text) -> text.lines() }
            .filter { val t = it.trim(); !t.startsWith("//") && !t.startsWith("*") && !t.startsWith("/**") }
        for (flag in LaunchFlag.entries) {
            assertEquals("${flag.vaultKey} appears once in code, as its constant", 1, code.sumOf { count("\"${flag.vaultKey}\"", it) })
        }
        for ((name, text) in all) {
            for (line in text.lines().filter { "vault.kvSet(" in it }) {
                for (key in listOf("LAUNCHED_KEY", "OWNER_KEY", "WelcomeGate.PENDING_KEY", "DELETE_OWED_KEY")) {
                    assertFalse("$name: $line", key in line)
                }
            }
        }
        val ledger = File(main, "LedgerStore.kt").readText()
        assertTrue(
            "withVault { vault -> vault.kvSet(key, bytes) }\n        // D-269 (decision 385): a launch flag's mirror follows the vault, only once the write succeeded.\n        LaunchMirror.follow(path, key, bytes)" in ledger,
        )
    }
}
