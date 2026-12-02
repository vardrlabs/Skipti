package com.vardrlabs.skipti

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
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
 * D-269 Task 2 (decisions 384 to 386, 394): Android's key-bound app lock. [KeyLock]'s every order and failure on a fake
 * [LockKeys] (the Keystore and the system prompt are proven on a device), [AppLock]'s closing and opening, the launch's
 * decision before the vault opens, the push paths that wait, and the whole loop against the REAL core: a vault whose key
 * is bound opens only while the holder holds it. iOS's twin follows the same steps.
 */
class KeyBoundLockTest {
    private lateinit var savedPlatform: (String) -> SkiptiKeystore
    private lateinit var savedBound: (String) -> Boolean
    private lateinit var savedErase: (String) -> Unit
    private val mirrors = mutableListOf<LaunchMirror>()

    private var downs = 0
    private var ups = 0
    private var heldAtDown: Boolean? = null
    private val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
    private var cancelled = 0

    @Before
    fun save() {
        savedPlatform = VaultKeys.platform
        savedBound = VaultKeys.bound
        savedErase = VaultKeys.eraseBound
        KeyHolder.shared.zero()
        AppLock.resetForTest()
        AppLock.holder = KeyHolder.shared
        AppLock.listenersDown = { downs++; heldAtDown = AppLock.holder.isHeld }
        AppLock.listenersUp = { ups++ }
        AppLock.canLockNow = { true }
        AppLock.schedule = { ms, run -> scheduled += ms to run; { cancelled++ } }
    }

    @After
    fun restore() {
        VaultKeys.platform = savedPlatform
        VaultKeys.bound = savedBound
        VaultKeys.eraseBound = savedErase
        mirrors.forEach { LaunchMirror.detach(it) }
        KeyHolder.shared.zero()
        AppLock.resetForTest()
        AppLock.holder = KeyHolder.shared
        AppLock.listenersDown = { CloudSync.appIsActive(false) }
        AppLock.listenersUp = { CloudSync.appIsActive(true) }
    }

    private val key = ByteArray(32) { (it * 5 + 1).toByte() }
    private val other = ByteArray(32) { (it * 3 + 2).toByte() }

    /** Both records in memory, every call logged, the releases scripted (unscripted: the bound record's key). */
    private class FakeKeys(var plainKey: ByteArray? = null, var boundKey: ByteArray? = null) : LockKeys {
        val log = mutableListOf<String>()
        val script = ArrayDeque<Release>()
        var failStoreBound = false
        var failStorePlain = false
        /** The lock-off write returns but does not persist (only a read-back can tell). */
        var lossyPlain = false
        var onRelease: () -> Unit = {}

        override fun plain(): ByteArray? = plainKey?.copyOf()
        override fun storePlain(key: ByteArray) {
            log += "storePlain"
            if (failStorePlain) throw IllegalStateException("disk full")
            if (!lossyPlain) plainKey = key.copyOf()
        }
        override fun deletePlain() { log += "deletePlain"; plainKey = null }
        override fun isBound(): Boolean = boundKey != null
        override fun storeBound(key: ByteArray) {
            log += "storeBound"
            if (failStoreBound) throw IllegalStateException("keystore refused")
            boundKey = key.copyOf()
        }
        override fun deleteBound() { log += "deleteBound"; boundKey = null }
        override suspend fun release(purpose: Purpose): Release {
            log += "release:$purpose"
            onRelease()
            return script.removeFirstOrNull() ?: boundKey?.let { Release.Key(it.copyOf()) } ?: Release.Broken
        }
    }

    private fun holder(): KeyHolder = KeyHolder()

    // ---- KeyLock: the unlock ----

    @Test
    fun the_unlock_releases_the_bound_key_into_the_holder_once() = runBlocking {
        val keys = FakeKeys(boundKey = key)
        val h = holder()
        assertEquals(LockOutcome.Opened, KeyLock(keys, h).unlock(lockOn = true))
        assertArrayEquals(key, h.read())
        assertEquals("one authentication, nothing deleted", listOf("release:UNLOCK"), keys.log)
        assertArrayEquals(key, keys.boundKey)
    }

    /** Negative: a cancel or a failed authentication leaves the vault closed and erases nothing. */
    @Test
    fun a_cancelled_or_failed_unlock_keeps_the_vault_closed_and_never_erases() = runBlocking {
        for ((answer, expected) in listOf(
            Release.Refused to LockOutcome.Refused,
            Release.Invalidated to LockOutcome.Failed(LockOutcome.Why.KEY_INVALIDATED),
            Release.Broken to LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE),
        )) {
            val keys = FakeKeys(boundKey = key).apply { script += answer }
            val h = holder()
            assertEquals("$answer", expected, KeyLock(keys, h).unlock(lockOn = true))
            assertFalse("$answer: nothing held", h.isHeld)
            assertArrayEquals("$answer: the bound record is still there", key, keys.boundKey)
            assertEquals("$answer: nothing deleted or written", listOf("release:UNLOCK"), keys.log)
        }
    }

    /** Decision 386: an install whose lock is on migrates at its first unlock; the old record goes only after the new
     *  one read back equal through the one authentication. */
    @Test
    fun the_first_unlock_migrates_and_deletes_the_old_record_only_after_the_read_back() = runBlocking {
        val keys = FakeKeys(plainKey = key)
        val h = holder()
        assertEquals(LockOutcome.Opened, KeyLock(keys, h).unlock(lockOn = true))
        assertEquals(listOf("storeBound", "release:UNLOCK", "deletePlain"), keys.log)
        assertNull(keys.plainKey)
        assertArrayEquals(key, keys.boundKey)
        assertArrayEquals(key, h.read())
    }

    @Test
    fun a_migration_that_does_not_read_back_keeps_the_old_record() = runBlocking {
        val cases = listOf<Pair<String, (FakeKeys) -> Unit>>(
            "cancelled" to { it.script += Release.Refused },
            "a different key read back" to { it.script += Release.Key(other.copyOf()) },
            "the new record broken" to { it.script += Release.Broken },
            "the key could not be wrapped" to { it.failStoreBound = true },
        )
        for ((name, setUp) in cases) {
            val keys = FakeKeys(plainKey = key).also(setUp)
            val h = holder()
            val outcome = KeyLock(keys, h).unlock(lockOn = true)
            assertTrue("$name: $outcome", outcome != LockOutcome.Opened)
            assertArrayEquals("$name: the old record is untouched", key, keys.plainKey)
            assertNull("$name: the new record is gone", keys.boundKey)
            assertFalse("$name: nothing held", h.isHeld)
            assertFalse("$name: the old record was never deleted", "deletePlain" in keys.log)
        }
    }

    @Test
    fun an_unlock_settles_what_a_step_cut_short_left() = runBlocking {
        // A turn-on or a migration cut short after the read-back: both records, the lock on: the old one goes.
        val both = FakeKeys(plainKey = key, boundKey = key)
        assertEquals(LockOutcome.Opened, KeyLock(both, holder()).unlock(lockOn = true))
        assertNull(both.plainKey)
        assertArrayEquals(key, both.boundKey)
        // A turn-off cut short before the lock-off record was written: the lock is off, the bound one is finished off.
        val off = FakeKeys(boundKey = key)
        val h = holder()
        assertEquals(LockOutcome.Opened, KeyLock(off, h).unlock(lockOn = false))
        assertEquals(listOf("release:UNLOCK", "storePlain", "deleteBound"), off.log)
        assertArrayEquals(key, off.plainKey)
        assertNull(off.boundKey)
        assertFalse("with the lock off nothing needs the holder", h.isHeld)
        // Negative: the lock-off record cannot be written, so the bound one stays and the key stays held.
        val stuck = FakeKeys(boundKey = key).apply { failStorePlain = true }
        val h2 = holder()
        assertEquals(LockOutcome.Opened, KeyLock(stuck, h2).unlock(lockOn = false))
        assertArrayEquals(key, stuck.boundKey)
        assertTrue(h2.isHeld)
    }

    @Test
    fun a_broken_bound_record_binds_again_from_the_old_one_and_never_without_it() = runBlocking {
        val keys = FakeKeys(plainKey = key, boundKey = other).apply { script += Release.Broken }
        val h = holder()
        assertEquals(LockOutcome.Opened, KeyLock(keys, h).unlock(lockOn = true))
        assertEquals(listOf("release:UNLOCK", "deleteBound", "storeBound", "release:UNLOCK", "deletePlain"), keys.log)
        assertArrayEquals(key, keys.boundKey)
        assertArrayEquals(key, h.read())
        // Without an old record nothing is deleted: fail closed.
        val alone = FakeKeys(boundKey = key).apply { script += Release.Broken }
        assertEquals(LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE), KeyLock(alone, holder()).unlock(lockOn = true))
        assertArrayEquals(key, alone.boundKey)
    }

    @Test
    fun two_different_keys_delete_neither() = runBlocking {
        val keys = FakeKeys(plainKey = other, boundKey = key)
        val h = holder()
        KeyLock(keys, h).unlock(lockOn = true)
        assertArrayEquals(other, keys.plainKey)
        assertArrayEquals(key, keys.boundKey)
        assertArrayEquals("the bound key is held: the vault decides", key, h.read())
    }

    @Test
    fun with_no_key_stored_there_is_nothing_to_release() = runBlocking {
        val keys = FakeKeys()
        assertEquals(LockOutcome.Opened, KeyLock(keys, holder()).unlock(lockOn = true))
        assertEquals(emptyList<String>(), keys.log)
    }

    // ---- KeyLock: on and off ----

    @Test
    fun turning_on_binds_reads_back_stores_the_setting_then_deletes() = runBlocking {
        val keys = FakeKeys(plainKey = key)
        val h = holder()
        val outcome = KeyLock(keys, h).turnOn { keys.log += "commitOn" }
        assertEquals(LockOutcome.Opened, outcome)
        assertEquals(listOf("storeBound", "release:TURN_ON", "commitOn", "deletePlain"), keys.log)
        assertArrayEquals(key, h.read())
    }

    @Test
    fun turning_on_that_does_not_finish_leaves_the_lock_off_as_it_was() = runBlocking {
        for (answer in listOf(Release.Refused, Release.Broken, Release.Key(other.copyOf()))) {
            val keys = FakeKeys(plainKey = key).apply { script += answer }
            var committed = false
            val outcome = KeyLock(keys, holder()).turnOn { committed = true }
            assertTrue("$answer", outcome != LockOutcome.Opened)
            assertFalse("$answer: the setting is not stored", committed)
            assertArrayEquals(key, keys.plainKey)
            assertNull(keys.boundKey)
        }
    }

    @Test
    fun turning_off_releases_stores_reads_back_then_deletes_and_zeroes() = runBlocking {
        val keys = FakeKeys(boundKey = key)
        val h = holder().apply { put(key) }
        val outcome = KeyLock(keys, h).turnOff { keys.log += "commitOff" }
        assertEquals(LockOutcome.Opened, outcome)
        assertEquals(listOf("release:TURN_OFF", "storePlain", "commitOff", "deleteBound"), keys.log)
        assertArrayEquals(key, keys.plainKey)
        assertFalse(h.isHeld)
        assertArrayEquals(ByteArray(32), h.storageSnapshot())
    }

    @Test
    fun turning_off_that_does_not_finish_leaves_the_lock_on_as_it_was() = runBlocking {
        val cases = listOf<Pair<String, (FakeKeys) -> Unit>>(
            "cancelled" to { it.script += Release.Refused },
            "invalidated" to { it.script += Release.Invalidated },
            "not written" to { it.failStorePlain = true },
            "written but not read back" to { it.lossyPlain = true },
            "a key unlike the held one" to { it.script += Release.Key(other.copyOf()) },
        )
        for ((name, setUp) in cases) {
            val keys = FakeKeys(boundKey = key).also(setUp)
            val h = holder().apply { put(key) }
            var committed = false
            val outcome = KeyLock(keys, h).turnOff { committed = true }
            assertTrue("$name: $outcome", outcome != LockOutcome.Opened)
            assertFalse("$name: the setting is not stored", committed)
            assertArrayEquals("$name: the bound record stays", key, keys.boundKey)
            assertArrayEquals("$name: the key stays held", key, h.read())
            assertFalse("$name", "deleteBound" in keys.log)
        }
    }

    @Test
    fun a_held_key_survives_the_screen_lock_going_and_nothing_else_moves_it() {
        val keys = FakeKeys(boundKey = key)
        val h = holder().apply { put(key) }
        assertTrue(KeyLock(keys, h).keepWithoutScreenLock())
        assertArrayEquals(key, keys.plainKey)
        assertNull(keys.boundKey)
        // Negatives: not held, or not bound, changes nothing.
        val locked = FakeKeys(boundKey = key)
        assertFalse(KeyLock(locked, holder()).keepWithoutScreenLock())
        assertEquals(emptyList<String>(), locked.log)
        val plain = FakeKeys(plainKey = key)
        assertFalse(KeyLock(plain, holder().apply { put(key) }).keepWithoutScreenLock())
        assertEquals(emptyList<String>(), plain.log)
        // A lock-off write that does not read back keeps the bound record.
        val lossy = FakeKeys(boundKey = key).apply { lossyPlain = true }
        assertFalse(KeyLock(lossy, holder().apply { put(key) }).keepWithoutScreenLock())
        assertArrayEquals(key, lossy.boundKey)
        // An old lock-off record unlike the held key never replaces the bound one.
        val unlike = FakeKeys(plainKey = other, boundKey = key)
        assertFalse(KeyLock(unlike, holder().apply { put(key) }).keepWithoutScreenLock())
        assertArrayEquals(key, unlike.boundKey)
        assertArrayEquals(other, unlike.plainKey)
    }

    // ---- The launch, before the vault opens ----

    @Test
    fun the_launch_decides_from_the_bound_record_and_the_vault_file() {
        val on = LockTimeout.TWO_MINUTES
        // A bound key needs the person whatever the setting or the phone says.
        for (timeout in LockTimeout.entries) for (available in listOf(true, false)) for (vault in listOf(true, false)) {
            assertTrue("bound $timeout $available $vault", AppLockRules.lockedAtLaunch(timeout, available, keyBound = true, vaultExists = vault))
        }
        assertTrue("on, possible, a ledger", AppLockRules.lockedAtLaunch(on, true, keyBound = false, vaultExists = true))
        assertFalse("a first launch has nothing to lock", AppLockRules.lockedAtLaunch(on, true, keyBound = false, vaultExists = false))
        assertFalse("off", AppLockRules.lockedAtLaunch(LockTimeout.OFF, true, keyBound = false, vaultExists = true))
        assertFalse("no screen lock", AppLockRules.lockedAtLaunch(on, false, keyBound = false, vaultExists = true))
        // Decision 394: the mirror without its vault never counts; with it, a missing or stale mirror locks.
        assertFalse(AppLockRules.launchedBefore(vaultExists = false))
        assertTrue(AppLockRules.launchedBefore(vaultExists = true))
        // C1 still holds: a re-creation in front after the decision keeps the state; anything else decides again.
        val open = AppLockRules.LockLife(locked = false, recreatedInFront = true, launchDecided = true)
        assertFalse(AppLockRules.launched(open, on, true, keyBound = true, vaultExists = true).locked)
        val fresh = AppLockRules.LockLife(recreatedInFront = true, launchDecided = false)
        assertTrue("never skipped before the first decision", AppLockRules.launched(fresh, on, true, keyBound = true, vaultExists = true).locked)
    }

    @Test
    fun the_launch_runs_before_anything_opens_the_vault() {
        val root = src("AppRoot.kt")
        val create = root.substringAfter("override fun onCreate(").substringBefore("\n    }\n")
        val launch = create.indexOf("if (proofArg() == null) AppLock.launch(applicationContext, CloudSync.vaultPathOf(applicationContext))")
        assertTrue("in onCreate", launch >= 0)
        assertTrue("after the setting loads, before the first frame", create.indexOf("AppLock.load(applicationContext)") in 0 until launch && launch < create.indexOf("setContent {"))
        assertEquals("one launch", 1, root.split("AppLock.launch(").size - 1)
        val effect = root.substringAfter("LaunchedEffect(vaultPath, erased, vaultRetry) {").substringBefore("\n    }\n")
        assertTrue("the vault opens only once unlocked", effect.indexOf("snapshotFlow { AppLock.locked }.first { !it }") in 0 until effect.indexOf("readVault()"))
        val resume = root.substringAfter("override fun onResume() {").substringBefore("\n    }\n")
        assertTrue("the cloud never starts while locked", "if (proofArg() == null && !AppLock.locked) {" in resume)
        assertTrue(resume.indexOf("AppLock.resumed = true") in 0 until resume.indexOf("CloudSync.appIsActive(true)"))
        val pause = root.substringAfter("override fun onPause() {").substringBefore("\n    }\n")
        assertTrue(pause.indexOf("AppLock.resumed = false") in 0 until pause.indexOf("CloudSync.appIsActive(false)"))
        val loading = root.substringAfter("when (kitLoaded) {").substringBefore("else -> if (AppLock.locked) {")
        assertTrue("a locked launch shows the lock while the vault waits", "null -> if (AppLock.locked) {" in loading && "AppLockScreen()" in loading)
        val read = root.substringAfter("suspend fun readVault(): VaultRecovery.Launch =").substringBefore("\n    }\n")
        assertTrue("the mirrors are seeded from each launch's open", "LaunchMirror.seed(vaultPath)" in read)
    }

    // ---- AppLock: closing and opening ----

    private fun unlockedAppLock(keys: FakeKeys) = runBlocking {
        AppLock.launchWith(available = true, keyBound = keys.isBound(), vaultExists = true)
        assertTrue(AppLock.locked)
        AppLock.resumed = true
        assertTrue(AppLock.unlockWith(keys))
    }

    @Test
    fun the_unlock_fills_the_holder_opens_and_brings_the_listeners_back() {
        val keys = FakeKeys(boundKey = key)
        unlockedAppLock(keys)
        assertFalse(AppLock.locked)
        assertArrayEquals(key, KeyHolder.shared.read())
        assertEquals("the listeners read on from the saved cursors", 1, ups)
        assertNull(AppLock.failure)
    }

    @Test
    fun the_background_close_zeroes_the_holder_then_stops_the_listeners() {
        unlockedAppLock(FakeKeys(boundKey = key))
        AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0)
        assertEquals("two minutes", 120_000L, scheduled.single().first)
        assertTrue("held until the timeout passes", KeyHolder.shared.isHeld)
        scheduled.single().second()
        assertTrue(AppLock.locked)
        assertFalse(KeyHolder.shared.isHeld)
        assertArrayEquals(ByteArray(32), KeyHolder.shared.storageSnapshot())
        assertEquals(1, downs)
        assertEquals("zeroed before the listeners came down", false, heldAtDown)
    }

    @Test
    fun a_return_past_the_timeout_closes_even_when_the_timer_never_ran() {
        unlockedAppLock(FakeKeys(boundKey = key))
        AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0)
        AppLock.cameToFrontWith(available = true, nowMs = 121_000)
        assertEquals("the timer was cancelled", 1, cancelled)
        assertTrue(AppLock.locked)
        assertFalse(KeyHolder.shared.isHeld)
        assertEquals(1, downs)
    }

    /** Negatives: a configuration change starts no close, a return inside the timeout keeps the key, and an unlock
     *  while not resumed leaves the cloud to onResume. */
    @Test
    fun what_does_not_close_the_lock() = runBlocking {
        unlockedAppLock(FakeKeys(boundKey = key))
        AppLock.wentToBackground(changingConfigurations = true, nowMs = 0, elapsedMs = 0)
        assertTrue("a rotation schedules nothing", scheduled.isEmpty())
        AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0)
        AppLock.cameToFrontWith(available = true, nowMs = 60_000)
        assertFalse(AppLock.locked)
        assertTrue(KeyHolder.shared.isHeld)
        assertEquals(0, downs)
        AppLock.resetForTest()
        KeyHolder.shared.zero()
        ups = 0
        AppLock.launchWith(available = true, keyBound = true, vaultExists = true)
        AppLock.resumed = false
        assertTrue(AppLock.unlockWith(FakeKeys(boundKey = key)))
        assertEquals(0, ups)
    }

    @Test
    fun a_cancelled_unlock_stays_locked_and_says_so() = runBlocking {
        AppLock.launchWith(available = true, keyBound = true, vaultExists = true)
        val keys = FakeKeys(boundKey = key).apply { script += Release.Refused }
        assertFalse(AppLock.unlockWith(keys))
        assertTrue(AppLock.locked)
        assertFalse(KeyHolder.shared.isHeld)
        assertEquals(AppLockCopy.FAILED, AppLock.failure)
        assertArrayEquals(key, keys.boundKey)
        val gone = FakeKeys(boundKey = key).apply { script += Release.Invalidated }
        assertFalse(AppLock.unlockWith(gone))
        assertEquals(AppLockCopy.KEY_INVALIDATED, AppLock.failure)
        assertArrayEquals("never erased", key, gone.boundKey)
    }

    @Test
    fun a_stop_while_the_unlock_prompt_is_up_is_not_time_away() = runBlocking {
        AppLock.launchWith(available = true, keyBound = true, vaultExists = true)
        val keys = FakeKeys(boundKey = key).apply {
            onRelease = { AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0) }
        }
        assertTrue(AppLock.unlockWith(keys))
        assertFalse(AppLock.away)
        assertTrue(scheduled.isEmpty())
        AppLock.cameToFrontWith(available = true, nowMs = 10_000_000)
        assertFalse("the screen lock's page was part of unlocking", AppLock.locked)
    }

    /** SKIPTI left while the turn-on prompt was up (Home on the screen lock's page) and the person finished it: the
     *  lock is now on, so the return counts that time away and closes, zeroing the key the turn-on just held. */
    @Test
    fun leaving_during_the_turn_on_prompt_still_counts_as_time_away() = runBlocking {
        AppLock.resetForTest(LockTimeout.OFF)
        AppLock.launchWith(available = true, keyBound = false, vaultExists = true)
        assertFalse(AppLock.locked)
        val keys = FakeKeys(plainKey = key).apply {
            onRelease = { AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0) }
        }
        var stored = false
        assertEquals(LockOutcome.Opened, AppLock.turnOnWith(keys, LockTimeout.ONE_MINUTE) { stored = true })
        assertTrue(stored)
        assertEquals(LockTimeout.ONE_MINUTE, AppLock.timeout)
        assertTrue("the key is held while still away", KeyHolder.shared.isHeld)
        AppLock.cameToFrontWith(available = true, nowMs = 61_000)
        assertTrue(AppLock.locked)
        assertFalse(KeyHolder.shared.isHeld)
    }

    /** The look found it: a lock the timer closed in the background asked its prompt from there, which ended at once
     *  as "Not unlocked", so the person came back to no prompt. The lock screen now asks on each front, while resumed. */
    @Test
    fun the_lock_screen_asks_only_on_a_front_while_resumed() {
        val before = AppLock.fronts
        AppLock.resumed = true
        assertEquals("a resume is a front", before + 1, AppLock.fronts)
        AppLock.resumed = false
        assertEquals("a pause is not", before + 1, AppLock.fronts)
        val screen = src("AppLock.kt").substringAfter("fun AppLockScreen() {").substringBefore("\n}\n")
        assertTrue("LaunchedEffect(AppLock.fronts) { if (AppLock.resumed) AppLock.unlock(context) }" in screen)
        assertFalse("LaunchedEffect(Unit) { AppLock.unlock(context) }" in screen)
    }

    @Test
    fun the_background_close_follows_the_timeout() {
        assertEquals(0L, AppLockRules.closesAfterMs(LockTimeout.IMMEDIATELY, true))
        assertEquals(60_000L, AppLockRules.closesAfterMs(LockTimeout.ONE_MINUTE, true))
        assertEquals(900_000L, AppLockRules.closesAfterMs(LockTimeout.FIFTEEN_MINUTES, true))
        assertNull(AppLockRules.closesAfterMs(LockTimeout.OFF, true))
        assertNull(AppLockRules.closesAfterMs(LockTimeout.TWO_MINUTES, false))
    }

    // ---- The whole loop on the real core ----

    private fun tempPath(): String = Files.createTempDirectory("keybound").resolve("ledger-vault.db").toString()

    /** The platform keystore contract in memory. */
    private class MemoryKeystore : SkiptiKeystore {
        var key: ByteArray? = null
        override fun provision(key: ByteArray) { this.key = key.copyOf() }
        override fun load(): ByteArray? = key?.copyOf()
        override fun destroy() { key = null }
    }

    /** [FakeKeys] whose lock-off record IS the vault's platform keystore, so the vault really depends on the holder once
     *  the old record is deleted. */
    private class VaultKeysFake(val platform: MemoryKeystore) : LockKeys {
        var bound: ByteArray? = null
        override fun plain(): ByteArray? = platform.load()
        override fun storePlain(key: ByteArray) = platform.provision(key)
        override fun deletePlain() = platform.destroy()
        override fun isBound(): Boolean = bound != null
        override fun storeBound(key: ByteArray) { bound = key.copyOf() }
        override fun deleteBound() { bound = null }
        override suspend fun release(purpose: Purpose): Release = bound?.let { Release.Key(it.copyOf()) } ?: Release.Broken
    }

    private fun assertNotHeld(block: () -> Unit) {
        try {
            block()
            fail("a locked vault opened")
        } catch (e: StoreException.Keystore) {
            assertTrue(e.v1, KeyHolder.NOT_HELD in e.v1)
        }
    }

    @Test
    fun a_bound_vault_opens_only_while_the_holder_holds_its_key() = runBlocking {
        val path = tempPath()
        val platform = MemoryKeystore()
        val previous = VaultKeys.platform
        VaultKeys.platform = { if (it == path) platform else previous(it) }
        val keys = VaultKeysFake(platform)
        val previousBound = VaultKeys.bound
        VaultKeys.bound = { if (it == path) keys.isBound() else previousBound(it) }
        val store = LedgerStore(path)
        store.rawKvSet("probe/k", byteArrayOf(4))

        AppLock.launchWith(available = true, keyBound = keys.isBound(), vaultExists = File(path).exists())
        assertTrue("an existing ledger with the lock on locks", AppLock.locked)
        assertTrue(AppLock.unlockWith(keys))
        assertNull("migrated: the old record is gone", platform.key)
        assertTrue(VaultKeys.forOpen(path) is HeldKeystore)
        assertArrayEquals(byteArrayOf(4), store.rawKvGet("probe/k"))
        assertFalse(VaultKeys.needsUser(path))

        AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0)
        scheduled.single().second()
        val before = File(path).readBytes()
        assertTrue(VaultKeys.needsUser(path))
        assertNotHeld { store.rawKvGet("probe/k") }
        assertNotHeld { store.rawKvSet("probe/k", byteArrayOf(5)) }
        assertArrayEquals("never written or re-keyed while locked", before, File(path).readBytes())

        AppLock.cameToFrontWith(available = true, nowMs = 1)
        assertTrue(AppLock.unlockWith(keys))
        assertArrayEquals(byteArrayOf(4), store.rawKvGet("probe/k"))
    }

    /** The erase removes every copy while locked: the platform entry, the bound record, the held key, even when the
     *  platform's destroy throws. */
    @Test
    fun the_erase_removes_every_copy_of_the_key() {
        val path = tempPath()
        var erasedBound = 0
        VaultKeys.eraseBound = { if (it == path) erasedBound++ }
        val failing = object : SkiptiKeystore {
            override fun provision(key: ByteArray) {}
            override fun load(): ByteArray? = null
            override fun destroy() = throw IllegalStateException("keystore busy")
        }
        VaultKeys.platform = { if (it == path) failing else savedPlatform(it) }
        KeyHolder.shared.put(key)
        try {
            VaultKeys.forErase(path).destroy()
            fail("the platform's failure was swallowed")
        } catch (_: IllegalStateException) {
        }
        assertEquals(1, erasedBound)
        assertFalse(KeyHolder.shared.isHeld)
    }

    // ---- The push paths with nobody present ----

    private class MemoryPending : PendingToken.Store {
        var token: String? = null
        override fun get(): String? = token
        override fun put(token: String) { this.token = token }
        override fun clear() { token = null }
    }

    @Test
    fun the_push_paths_wait_while_the_key_waits_for_the_person() {
        val pending = MemoryPending()
        val delivered = mutableListOf<String>()
        LockedPaths.newToken("tok-1", waits = true, pending = pending) { delivered += it }
        assertEquals(emptyList<String>(), delivered)
        assertEquals("tok-1", pending.token)
        LockedPaths.newToken("tok-2", waits = true, pending = pending) { delivered += it }
        assertEquals("the newest waits", "tok-2", pending.token)
        // Negative: not waiting, it goes now and nothing is kept.
        val now = MemoryPending()
        LockedPaths.newToken("tok-3", waits = false, pending = now) { delivered += it }
        assertEquals(listOf("tok-3"), delivered)
        assertNull(now.token)
        // At the unlock it is written, then forgotten; a delivery that throws keeps it.
        try {
            PendingToken.flush(pending) { throw IllegalStateException("offline") }
        } catch (_: IllegalStateException) {
        }
        assertEquals("tok-2", pending.token)
        PendingToken.flush(pending) { delivered += it }
        assertEquals(listOf("tok-3", "tok-2"), delivered)
        assertNull(pending.token)

        var read = 0
        LockedPaths.approvedPush(waits = true) { read++ }
        assertEquals(0, read)
        LockedPaths.approvedPush(waits = false) { read++ }
        assertEquals(1, read)

        val service = src("Push.kt").substringAfter("class SkiptiMessagingService").substringBefore("\n}\n")
        assertTrue("LockedPaths.newToken(token, waits(), PendingToken.Prefs(applicationContext)) { Push.tokenChanged(it, store()) }" in service)
        assertTrue("LockedPaths.approvedPush(waits()) { Approval.approvedPushArrived(store()) }" in service)
        assertTrue("return VaultKeys.needsUser(CloudSync.vaultPathOf(applicationContext))" in service)
        assertEquals("no other vault open in the service", 2, service.split("store()").size - 1 - 1)
        val unlock = src("AppLock.kt").substringAfter("suspend fun unlock(context: Context) {").substringBefore("\n    }\n")
        assertTrue("the unlock writes the waiting token", "PendingToken.flush(PendingToken.Prefs(context)) { Push.tokenChanged(it, LedgerStore(path)) }" in unlock)
    }

    @Test
    fun the_mirrors_are_seeded_from_the_vault() {
        val mirror = LaunchMirror(object : LaunchMirror.Store {
            val map = mutableMapOf<String, Boolean>()
            override fun get(key: String) = map[key]
            override fun put(key: String, value: Boolean) { map[key] = value }
            override fun remove(key: String) { map.remove(key) }
        }, tempPath()).also { LaunchMirror.attach(it); mirrors += it }
        mirror.store.put(LaunchFlag.DELETE_OWED.prefKey, true)
        val vault = mapOf(LAUNCHED_KEY to byteArrayOf(1), Account.OWNER_KEY to "uid".toByteArray(), WelcomeGate.PENDING_KEY to byteArrayOf(0))
        LaunchMirror.seed(mirror.vaultPath) { vault[it] }
        assertEquals(true, mirror.read(LaunchFlag.LAUNCHED_BEFORE))
        assertEquals(true, mirror.read(LaunchFlag.HAS_ACCOUNT))
        assertEquals(false, mirror.read(LaunchFlag.WELCOME_PENDING))
        assertNull("absent in the vault, absent in the mirror", mirror.read(LaunchFlag.DELETE_OWED))
        // A read that fails leaves the mirror as it was.
        LaunchMirror.seed(mirror.vaultPath) { throw IllegalStateException("locked") }
        assertEquals(true, mirror.read(LaunchFlag.LAUNCHED_BEFORE))
    }

    // ---- The phone's half, by its source (the Keystore and the prompt run only on a device) ----

    private fun src(name: String) = File("src/main/java/com/vardrlabs/skipti/$name").readText()

    @Test
    fun the_bound_key_is_made_and_released_as_decided() {
        val keys = src("KeyLock.kt").substringAfter("class AndroidLockKeys(")
        for (needle in listOf(
            "KeyProtection.Builder(KeyProperties.PURPOSE_DECRYPT)",
            ".setUserAuthenticationRequired(true)",
            ".setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)",
            ".setInvalidatedByBiometricEnrollment(false)",
            "if (strongBox && Build.VERSION.SDK_INT >= 31) setIsStrongBoxBacked(true)",
            "PackageManager.FEATURE_STRONGBOX_KEYSTORE",
            "it is StrongBoxUnavailableException",
            "BiometricPrompt.CryptoObject(cipher)",
            "cont.resume(result.cryptoObject?.cipher)",
            "Release.Key(authenticated.doFinal(record.sealed))",
            "catch (_: KeyPermanentlyInvalidatedException) {",
            "KeyHolder.wipe(wrapping)",
        )) assertTrue("AndroidLockKeys: $needle", needle in keys)
        assertFalse("decrypt is the bound key's only purpose", "PURPOSE_ENCRYPT" in keys)
        // No prompt anywhere in the app authenticates without a CryptoObject (CodeQL #16).
        val all = File("src/main/java/com/vardrlabs/skipti").listFiles { f -> f.name.endsWith(".kt") }!!.associate { it.name to it.readText() }
        val prompts = all.mapValues { it.value.split(".authenticate(").size - 1 }.filterValues { it > 0 }
        assertEquals(mapOf("KeyLock.kt" to 1), prompts.filterKeys { "BiometricPrompt" in all.getValue(it) })
        assertTrue("prompt.authenticate(\n            BiometricPrompt.CryptoObject(cipher)," in keys)
        assertFalse("the old prompt is gone", "systemUnlockPrompt" in src("AppLock.kt"))
        // Writes the steps order on are durable.
        assertTrue(".commit()\n        check(written) { \"the wrapped vault key was not written\" }" in src("AndroidKeystore.kt"))
        assertFalse(".apply()" in src("AndroidKeystore.kt"))
        assertTrue("check(prefs(context).edit().putString(SEALED, text).commit())" in src("KeyLock.kt"))
    }
}
