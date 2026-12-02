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
        AppLock.rescue = {}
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
        /** D-269 fix wave: the phone has a screen lock (I3); the key-less authentication's answers (C1, I1). */
        var screenLock = true
        val confirms = ArrayDeque<Confirm>()
        /** I1: the lock-off read throws this many times before it reads. */
        var plainThrows = 0
        var releaseThrows: Throwable? = null

        override fun plain(): ByteArray? {
            if (plainThrows > 0) {
                plainThrows--
                throw IllegalStateException("keystore busy")
            }
            return plainKey?.copyOf()
        }
        override fun canLock(): Boolean = screenLock
        override suspend fun confirm(purpose: Purpose): Confirm {
            log += "confirm:$purpose"
            return confirms.removeFirstOrNull() ?: Confirm.PASSED
        }
        override fun storePlain(key: ByteArray) {
            log += "storePlain"
            if (failStorePlain) throw IllegalStateException("disk full")
            if (!lossyPlain) plainKey = key.copyOf()
        }
        override fun deletePlain() { log += "deletePlain"; plainKey = null }
        /** Verification (5): what a store leaves before it fails (the record's slot written), and a delete that fails. */
        var marker = false
        var failDeleteBound = false
        override fun isBound(): Boolean = boundKey != null || marker
        override fun storeBound(key: ByteArray) {
            log += "storeBound"
            marker = true
            if (failStoreBound) throw IllegalStateException("keystore refused")
            boundKey = key.copyOf()
        }
        override fun deleteBound() {
            log += "deleteBound"
            if (failDeleteBound) throw IllegalStateException("the delete did not land")
            boundKey = null
            marker = false
        }
        override suspend fun release(purpose: Purpose): Release {
            log += "release:$purpose"
            onRelease()
            releaseThrows?.let { throw it }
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

    /** D-269 fix wave (C1): a migration that does not read back keeps the old record, AND never keeps the lock closed
     *  while that record reads: a cancel stays locked (the person said no), anything else opens from today's storage
     *  (after the read-back's own authentication, or one key-less authentication when there was none). */
    @Test
    fun a_migration_that_does_not_read_back_keeps_the_old_record() = runBlocking {
        val cases = listOf<Triple<String, (FakeKeys) -> Unit, LockOutcome>>(
            Triple("cancelled", { it.script += Release.Refused }, LockOutcome.Refused),
            Triple("a different key read back", { it.script += Release.Key(other.copyOf()) }, LockOutcome.Opened),
            Triple("the new record broken", { it.script += Release.Broken }, LockOutcome.Opened),
            Triple("the new record gone", { it.script += Release.Invalidated }, LockOutcome.Opened),
            Triple("the key could not be wrapped", { it.failStoreBound = true }, LockOutcome.Opened),
        )
        for ((name, setUp, expected) in cases) {
            val keys = FakeKeys(plainKey = key).also(setUp)
            val h = holder()
            var answered = 0
            val outcome = KeyLock(keys, h) { answered++ }.unlock(lockOn = true)
            assertEquals(name, expected, outcome)
            assertEquals("$name: the notice stays unanswered", 0, answered)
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
        // D-269 fix wave (I1): with no ledger file; a ledger with no key asks first (a_ledger_with_no_key_...).
        val keys = FakeKeys()
        assertEquals(LockOutcome.Opened, KeyLock(keys, holder()).unlock(lockOn = true, vaultExists = false))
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

    // ---- D-269 fix wave: the review's Critical and Importants, on the fake ----

    /** C1: a bind whose store fails never locks the person out while the old record reads: one key-less authentication
     *  opens from today's storage; a refusal stays locked (never an erase); with no way to ask on a phone with a screen
     *  lock, it stays closed and says nothing was changed; with no screen lock, the lock is not available and it opens. */
    @Test
    fun a_bind_that_cannot_be_stored_falls_back_to_todays_storage_and_opens() = runBlocking {
        val cases = listOf(
            Triple(Confirm.PASSED, true, LockOutcome.Opened),
            Triple(Confirm.REFUSED, true, LockOutcome.Refused),
            Triple(Confirm.UNAVAILABLE, true, LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)),
            // The screen lock went between the bind and the fallback: the lock is not available, so it opens.
            Triple(Confirm.UNAVAILABLE, false, LockOutcome.Opened),
        )
        for ((answer, lockAtFallback, expected) in cases) {
            val keys = FakeKeys(plainKey = key).apply {
                failStoreBound = true
                confirms += answer
            }
            var asked = 0
            val phone = object : LockKeys by keys {
                override fun canLock(): Boolean = asked++ == 0 || lockAtFallback
            }
            val h = holder()
            var answered = 0
            val outcome = KeyLock(phone, h) { answered++ }.unlock(lockOn = true)
            assertEquals("$answer lock=$lockAtFallback", expected, outcome)
            assertEquals("$answer", listOf("storeBound", "deleteBound", "confirm:UNLOCK"), keys.log)
            assertFalse("$answer: nothing held (the key is not bound)", h.isHeld)
            assertEquals("$answer: never answered", 0, answered)
            assertArrayEquals("$answer: the old record is untouched", key, keys.plainKey)
            assertNull("$answer: no bound leftover", keys.boundKey)
        }
    }

    /** I1: a lock-off read that throws is "unreadable", never "no key": nothing opens, nothing is bound or asked; the
     *  next unlock (the read works again) binds as usual. */
    @Test
    fun a_lock_off_read_that_throws_never_opens() = runBlocking {
        val keys = FakeKeys(plainKey = key).apply { plainThrows = 1 }
        val h = holder()
        assertEquals(LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE), KeyLock(keys, h).unlock(lockOn = true))
        assertEquals("nothing asked, stored or deleted", emptyList<String>(), keys.log)
        assertFalse(h.isHeld)
        assertEquals(LockOutcome.Opened, KeyLock(keys, h).unlock(lockOn = true))
        assertEquals(listOf("storeBound", "release:UNLOCK", "deletePlain"), keys.log)
        // A dead bound record beside a lock-off read that throws: unreadable (no proof the key is gone), nothing deleted.
        val dead = FakeKeys(plainKey = key, boundKey = other).apply { script += Release.Invalidated; plainThrows = 1 }
        assertEquals(LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE), KeyLock(dead, holder()).unlock(lockOn = true))
        assertArrayEquals(other, dead.boundKey)
        assertArrayEquals(key, dead.plainKey)
    }

    /** I1: a ledger with no key at all cannot open; the screen that says so (with its erase) is reached only through an
     *  authentication. With no ledger file there is nothing to protect. */
    @Test
    fun a_ledger_with_no_key_opens_only_through_an_authentication() = runBlocking {
        for ((answer, expected) in listOf(Confirm.PASSED to LockOutcome.Opened, Confirm.REFUSED to LockOutcome.Refused)) {
            val keys = FakeKeys().apply { confirms += answer }
            assertEquals("$answer", expected, KeyLock(keys, holder()).unlock(lockOn = true, vaultExists = true))
            assertEquals(listOf("confirm:UNLOCK"), keys.log)
        }
        val none = FakeKeys()
        assertEquals(LockOutcome.Opened, KeyLock(none, holder()).unlock(lockOn = true, vaultExists = false))
        assertEquals(emptyList<String>(), none.log)
    }

    /** I3 (iOS's A1 carried over): a bound record whose key is gone, with the lock-off record still readable, is deleted
     *  and bound again; without a screen lock the old record simply opens (no bind that must fail). Without a readable
     *  old record the cause stands and nothing is deleted. */
    @Test
    fun a_gone_bound_key_with_a_readable_old_record_binds_again() = runBlocking {
        val keys = FakeKeys(plainKey = key, boundKey = other).apply { script += Release.Invalidated }
        val h = holder()
        var answered = 0
        assertEquals(LockOutcome.Opened, KeyLock(keys, h) { answered++ }.unlock(lockOn = true))
        assertEquals(listOf("release:UNLOCK", "deleteBound", "storeBound", "release:UNLOCK", "deletePlain"), keys.log)
        assertArrayEquals(key, keys.boundKey)
        assertArrayEquals(key, h.read())
        assertEquals("answered once the new record read back", 1, answered)
        // No screen lock: the dead record goes, the old record opens, nothing is bound.
        val bare = FakeKeys(plainKey = key, boundKey = other).apply { script += Release.Invalidated; screenLock = false }
        assertEquals(LockOutcome.Opened, KeyLock(bare, holder()).unlock(lockOn = true))
        assertEquals(listOf("release:UNLOCK", "deleteBound"), bare.log)
        assertArrayEquals(key, bare.plainKey)
        // A broken record with no screen lock: the same.
        val broken = FakeKeys(plainKey = key, boundKey = other).apply { script += Release.Broken; screenLock = false }
        assertEquals(LockOutcome.Opened, KeyLock(broken, holder()).unlock(lockOn = true))
        assertEquals(listOf("release:UNLOCK", "deleteBound"), broken.log)
        // Negative: nothing readable left, the cause stands, nothing deleted.
        val alone = FakeKeys(boundKey = other).apply { script += Release.Invalidated }
        assertEquals(LockOutcome.Failed(LockOutcome.Why.KEY_INVALIDATED), KeyLock(alone, holder()).unlock(lockOn = true))
        assertArrayEquals(other, alone.boundKey)
    }

    /** Without a screen lock the lock cannot be used: an unbound key is never bound (the bind could only fail). */
    @Test
    fun without_a_screen_lock_nothing_is_bound() = runBlocking {
        val keys = FakeKeys(plainKey = key).apply { screenLock = false }
        assertEquals(LockOutcome.Opened, KeyLock(keys, holder()).unlock(lockOn = true))
        assertEquals(emptyList<String>(), keys.log)
        assertArrayEquals(key, keys.plainKey)
    }

    /** Decisions 397 and 398: the notice counts as answered only once a bound key read back through the person: a
     *  bind's equal read-back (the unlock's or the turn-on's), or an unlock of a key already bound. Never on a refusal. */
    @Test
    fun the_notice_is_answered_only_after_a_bound_key_reads_back() = runBlocking {
        var answered = 0
        val migrated = FakeKeys(plainKey = key).apply { onRelease = { assertEquals("not before the read-back", 0, answered) } }
        KeyLock(migrated, holder()) { answered++ }.unlock(lockOn = true)
        assertEquals(1, answered)
        answered = 0
        KeyLock(FakeKeys(boundKey = key), holder()) { answered++ }.unlock(lockOn = true)
        assertEquals("a key already bound reads as answered", 1, answered)
        answered = 0
        KeyLock(FakeKeys(plainKey = key), holder()) { answered++ }.turnOn {}
        assertEquals("turning on from Off (395's question says the same) answers it", 1, answered)
        answered = 0
        KeyLock(FakeKeys(plainKey = key).apply { script += Release.Refused }, holder()) { answered++ }.unlock(lockOn = true)
        KeyLock(FakeKeys(boundKey = key).apply { script += Release.Refused }, holder()) { answered++ }.unlock(lockOn = true)
        KeyLock(FakeKeys(plainKey = key).apply { script += Release.Refused }, holder()) { answered++ }.turnOn {}
        assertEquals("a refusal answers nothing", 0, answered)
    }

    /** M1: a released key of the wrong length is an unreadable record, never a crash. */
    @Test
    fun a_wrong_length_key_is_unreadable_never_a_crash() = runBlocking {
        val keys = FakeKeys(boundKey = key).apply { script += Release.Key(ByteArray(16)) }
        val h = holder()
        assertEquals(LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE), KeyLock(keys, h).unlock(lockOn = true))
        assertFalse(h.isHeld)
        assertArrayEquals(key, keys.boundKey)
    }

    /** M2: during the turn-on prompt SKIPTI is open, so the holder carries the key (an open reads the record just
     *  stored as bound); it is zeroed when the turn-on does not finish, and a cancelled coroutine deletes the record it
     *  stored, unverified. */
    @Test
    fun the_turn_on_prompt_carries_the_key_and_a_cancel_cleans_up() = runBlocking {
        val h = holder()
        val keys = FakeKeys(plainKey = key).apply { onRelease = { assertTrue("held during the prompt", h.isHeld) } }
        assertEquals(LockOutcome.Opened, KeyLock(keys, h).turnOn {})
        assertTrue(h.isHeld)
        val h2 = holder()
        val refused = FakeKeys(plainKey = key).apply { script += Release.Refused }
        assertEquals(LockOutcome.Refused, KeyLock(refused, h2).turnOn {})
        assertFalse("zeroed when it did not finish", h2.isHeld)
        val h3 = holder()
        val cancelled = FakeKeys(plainKey = key).apply { releaseThrows = kotlinx.coroutines.CancellationException("left") }
        try {
            KeyLock(cancelled, h3).turnOn {}
            fail("the cancel was swallowed")
        } catch (_: kotlinx.coroutines.CancellationException) {
        }
        assertNull("the unverified record is gone", cancelled.boundKey)
        assertArrayEquals("the old record stays", key, cancelled.plainKey)
        assertFalse(h3.isHeld)
    }

    /** I2 (iOS's order): the background timer runs the screen-lock rescue before it closes, and a phone that can no
     *  longer lock is not closed (it would zero the only copy left). */
    @Test
    fun the_background_timer_runs_the_rescue_before_it_closes() {
        val keys = FakeKeys(boundKey = key)
        unlockedAppLock(keys)
        val order = mutableListOf<String>()
        AppLock.rescue = { order += "rescue:${AppLock.holder.isHeld}"; AppLock.keepIfScreenLockGoneWith(available = false, keys = keys) }
        AppLock.listenersDown = { order += "down" }
        AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0)
        AppLock.canLockNow = { false }
        scheduled.single().second()
        assertEquals("the rescue ran first, with the key still held", listOf("rescue:true"), order)
        assertFalse("no screen lock: not closed", AppLock.locked)
        assertArrayEquals("the key went back to today's storage", key, keys.plainKey)
        assertNull(keys.boundKey)
        // Negative: with the screen lock still there, the rescue changes nothing and the lock closes.
        AppLock.resetForTest()
        KeyHolder.shared.zero()
        scheduled.clear()
        AppLock.canLockNow = { true }
        val kept = FakeKeys(boundKey = key)
        unlockedAppLock(kept)
        order.clear()
        AppLock.rescue = { order += "rescue"; AppLock.keepIfScreenLockGoneWith(available = true, keys = kept) }
        AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0)
        scheduled.single().second()
        assertEquals(listOf("rescue", "down"), order)
        assertTrue(AppLock.locked)
        assertArrayEquals(key, kept.boundKey)
        assertNull(kept.plainKey)
    }

    /** M5: the resume that ends a pause made while the unlock prompt was up (the screen lock's own page) is not a new
     *  front, so a cancel there does not re-ask in a loop; any other resume is one. */
    @Test
    fun a_pause_during_the_unlock_prompt_is_not_a_new_front() = runBlocking {
        AppLock.launchWith(available = true, keyBound = true, vaultExists = true)
        AppLock.resumed = true
        val before = AppLock.fronts
        val keys = FakeKeys(boundKey = key).apply {
            script += Release.Refused
            onRelease = { AppLock.resumed = false }
        }
        assertFalse(AppLock.unlockWith(keys))
        AppLock.resumed = true
        assertEquals("the credential page going is not a front", before, AppLock.fronts)
        AppLock.resumed = false
        AppLock.resumed = true
        assertEquals("a later return is", before + 1, AppLock.fronts)
        // Verification (2): a trip home during the prompt (a pause AND a real stop) is a front on the return, so the lock
        // screen asks again instead of leaving "Not unlocked" with no prompt.
        val home = FakeKeys(boundKey = key).apply {
            script += Release.Refused
            onRelease = {
                AppLock.resumed = false
                AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0)
            }
        }
        assertFalse(AppLock.unlockWith(home))
        AppLock.cameToFrontWith(available = true, nowMs = 1)
        AppLock.resumed = true
        assertEquals("the return from home asks again", before + 2, AppLock.fronts)
    }

    /** Decision 398: the lock screen shows the notice (and its Unlock binds) while the next unlock would bind and the
     *  notice is unanswered; the flag counts only with its vault file; a launch with no vault forgets it. */
    @Test
    fun the_lock_screen_shows_the_notice_until_it_is_answered() = runBlocking {
        assertTrue(AppLockRules.noticeShows(answered = false, keyBound = false, lockOn = true))
        assertFalse("answered", AppLockRules.noticeShows(answered = true, keyBound = false, lockOn = true))
        assertFalse("a key already bound", AppLockRules.noticeShows(answered = false, keyBound = true, lockOn = true))
        assertFalse("the lock off binds nothing", AppLockRules.noticeShows(answered = false, keyBound = false, lockOn = false))
        assertTrue(AppLockRules.answered(flag = true, vaultExists = true))
        assertFalse("394's rule: never without its vault file", AppLockRules.answered(flag = true, vaultExists = false))
        assertFalse(AppLockRules.answered(flag = false, vaultExists = true))

        var flag = false
        var cleared = 0
        AppLock.noticeFlag = { flag }
        AppLock.writeNotice = { flag = true }
        AppLock.clearNotice = { cleared++; flag = false }
        AppLock.keyBoundNow = { false }
        AppLock.vaultExistsNow = { true }
        try {
            AppLock.launchWith(available = true, keyBound = false, vaultExists = true)
            assertTrue(AppLock.locked)
            assertTrue("an unanswered install sees the notice on its lock screen", AppLock.noticeShows)
            val refused = FakeKeys(plainKey = key).apply { script += Release.Refused }
            assertFalse(AppLock.unlockWith(refused, vaultExists = true))
            assertFalse("a refusal leaves it unset", flag)
            assertTrue(AppLock.noticeShows)
            val keys = FakeKeys(plainKey = key)
            AppLock.resumed = true
            assertTrue(AppLock.unlockWith(keys, vaultExists = true))
            assertTrue("written after the read-back", flag)
            assertFalse(AppLock.noticeShows)
            // The next close: answered and bound, the ordinary lock.
            AppLock.keyBoundNow = { true }
            AppLock.wentToBackground(changingConfigurations = false, nowMs = 0, elapsedMs = 0)
            scheduled.single().second()
            assertTrue(AppLock.locked)
            assertFalse(AppLock.noticeShows)
            // A launch with no vault file forgets the flag (394's rule; the next ledger asks again).
            AppLock.resetForTest()
            AppLock.launchWith(available = true, keyBound = false, vaultExists = false)
            assertEquals(1, cleared)
            assertFalse(flag)
        } finally {
            AppLock.noticeFlag = { false }
            AppLock.writeNotice = {}
            AppLock.clearNotice = {}
            AppLock.keyBoundNow = { false }
            AppLock.vaultExistsNow = { true }
        }
    }

    /** I4 (decision 395): the turn-on question from Off, the recovery screen's cause and its own paragraph, the lock's
     *  launch-time check and the erase that lets the launch decide again. */
    @Test
    fun the_turn_on_question_and_the_cause_screen_are_drawn() {
        for (current in LockTimeout.entries) for (choice in LockTimeout.entries) {
            assertEquals("$choice over $current", choice != LockTimeout.OFF && current == LockTimeout.OFF, AppLockRules.asksToTurnOn(choice, current))
        }
        val page = src("AppLock.kt").substringAfter("fun AppLockPage(").substringBefore("\n}\n")
        for (needle in listOf(
            "AppLockRules.asksToTurnOn(choice, AppLock.timeout) -> askingOn = choice",
            "title = { Text(AppLockCopy.CONFIRM_ON_TITLE) }", "text = { Text(AppLockCopy.CONFIRM_ON_BODY) }",
            "Text(AppLockCopy.CONFIRM_ON)", "Text(AppLockCopy.KEEP_OFF)",
        )) assertTrue("AppLockPage: $needle", needle in page)
        assertTrue("turnOn only from the question's Turn on",
            page.indexOf("askingOn?.let { choice ->") in 0 until page.indexOf("AppLock.turnOn(context, choice)"))
        assertEquals(VaultRecoveryCopy.EXPLAIN_KEY_GONE, VaultRecoveryCopy.explain(AppLockCopy.KEY_GONE))
        assertEquals(VaultRecoveryCopy.EXPLAIN, VaultRecoveryCopy.explain("anything else"))
        assertFalse("no try again first for this cause", "try again first" in VaultRecoveryCopy.EXPLAIN_KEY_GONE)
        val root = src("AppRoot.kt")
        assertTrue("if (AppLock.keyLost && vaultScreen == null) vaultScreen = VaultRecovery.Screen(AppLockCopy.KEY_GONE)" in root)
        val effect = root.substringAfter("LaunchedEffect(vaultPath, erased, vaultRetry) {").substringBefore("\n    }\n")
        assertTrue("checked before the wait for the unlock",
            effect.indexOf("AppLock.lostAtLaunch(context)") in 0 until effect.indexOf("snapshotFlow { AppLock.locked }.first { !it }"))
        assertTrue("an erase lets the launch decide again", "AppLock.afterErase(context, vaultPath)" in root)
        val screen = src("AppLock.kt").substringAfter("fun AppLockScreen() {").substringBefore("\n}\n")
        assertTrue("if (AppLock.noticeShows) AppLockCopy.NOTICE else AppLockCopy.DETAIL" in screen)
        assertTrue("if (AppLock.noticeShows) AppLockCopy.UNLOCK_BIND else AppLockCopy.UNLOCK" in screen)
        // M3: the setting's write must reach the disk before a step deletes the old record.
        assertTrue("check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, choice.stored).commit())" in src("AppLock.kt"))
        // The erase forgets the notice with the ledger.
        assertTrue(".remove(AppLock.NOTICE_KEY).commit()" in src("VaultKeys.kt"))
    }

    /** Verification (5): a bound leftover whose delete fails still reads as bound, so the C1 fallback holds the old key
     *  (every open then reads it) instead of opening onto an empty holder and the recovery screen while the old record
     *  reads. The same for a dead record settled without a screen lock. */
    @Test
    fun a_bound_leftover_that_cannot_be_deleted_never_strands_the_open() = runBlocking {
        val keys = FakeKeys(plainKey = key).apply { failStoreBound = true; failDeleteBound = true }
        val h = holder()
        assertEquals(LockOutcome.Opened, KeyLock(keys, h).unlock(lockOn = true))
        assertTrue("the leftover still reads as bound", keys.isBound())
        assertArrayEquals("the open reads the old key from the holder", key, h.read())
        assertArrayEquals("the old record untouched", key, keys.plainKey)
        val dead = FakeKeys(plainKey = key, boundKey = other).apply {
            script += Release.Invalidated
            screenLock = false
            failDeleteBound = true
        }
        val h2 = holder()
        assertEquals(LockOutcome.Opened, KeyLock(dead, h2).unlock(lockOn = true))
        assertArrayEquals(key, h2.read())
        // Negative: with the leftover deleted nothing is held (the key opens from today's storage as before).
        val clean = FakeKeys(plainKey = key).apply { failStoreBound = true }
        val h3 = holder()
        assertEquals(LockOutcome.Opened, KeyLock(clean, h3).unlock(lockOn = true))
        assertFalse(h3.isHeld)
    }

    /** Verification (3, 4): the key-gone screen says trying again will not open it, so Try again is not its primary
     *  action (twin of iOS's), and its paragraph speaks with no first person. */
    @Test
    fun the_key_gone_screen_does_not_lead_with_try_again() {
        assertFalse(VaultRecovery.retryLeads(AppLockCopy.KEY_GONE))
        assertTrue(VaultRecovery.retryLeads(VaultRecoveryCopy.WRONG_KEY))
        assertTrue(VaultRecovery.retryLeads("anything else"))
        val screen = src("AccountOwner.kt").substringAfter("fun VaultRecoveryScreen(").substringBefore("\n}\n")
        assertTrue(
            "if (VaultRecovery.retryLeads(reason)) {\n                    PrimaryAction(VaultRecoveryCopy.TRY_AGAIN, dark, enabled = !busy) { onRetry() }\n" +
                "                } else {\n                    SecondaryAction(VaultRecoveryCopy.TRY_AGAIN, dark, enabled = !busy) { onRetry() }" in screen,
        )
        for (line in listOf(VaultRecoveryCopy.EXPLAIN_KEY_GONE, AppLockCopy.NOTICE, AppLockCopy.KEY_GONE, AppLockCopy.UNLOCK_BIND)) {
            assertFalse("no first person: $line", Regex("\\b(us|we|our)\\b", RegexOption.IGNORE_CASE).containsMatchIn(line))
        }
        assertTrue("not Vardr Labs" in VaultRecoveryCopy.EXPLAIN_KEY_GONE)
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
        assertFalse(AppLock.keyLost)
        assertFalse(AppLock.unlockWith(gone))
        // D-269 fix wave (I4): the gone key goes to the recovery screen with its cause, not a line under Unlock.
        assertTrue(AppLock.keyLost)
        assertNull(AppLock.failure)
        assertTrue(AppLock.locked)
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
        // Decision 398: never by itself while the notice shows (the person reads it and taps the binding Unlock).
        assertTrue("LaunchedEffect(AppLock.fronts) { if (AppLock.resumed && !AppLock.noticeShows) AppLock.unlock(context) }" in screen)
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
        override fun canLock(): Boolean = true
        override suspend fun confirm(purpose: Purpose): Confirm = Confirm.PASSED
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
            // D-269 fix wave (M4): StrongBox wherever the phone has one; ANY StrongBox failure falls back to the TEE.
            "if (strongBox) setIsStrongBoxBacked(true)",
            "PackageManager.FEATURE_STRONGBOX_KEYSTORE",
            "            } catch (_: Exception) {\n                // Refused by StrongBox",
            // I3: a record whose Keystore key is gone is Invalidated (the cause), never Broken ("Try again").
            "} ?: return Release.Invalidated",
            // M1: only a vault key's length is wrapped, and only a vault key's length is released.
            "require(key.size == KeyHolder.KEY_LENGTH) { KeyHolder.WRONG_LENGTH }",
            "if (key.size == KeyHolder.KEY_LENGTH) Release.Key(key) else Release.Broken",
            "BiometricPrompt.CryptoObject(cipher)",
            // Verification (1): only the cipher built over the Keystore key counts as an authentication.
            "if (cont.isActive) cont.resume(result.cryptoObject?.cipher?.takeIf { it === cipher })",
            "val key = authenticated.doFinal(record.sealed)",
            "catch (_: KeyPermanentlyInvalidatedException) {",
            "KeyHolder.wipe(wrapping)",
        )) assertTrue("AndroidLockKeys: $needle", needle in keys)
        assertFalse("decrypt is the bound key's only purpose", "PURPOSE_ENCRYPT" in keys)
        assertFalse("no StrongBox gate on a later API", "SDK_INT >= 31" in keys)
        assertFalse("never whatever cipher the result carries", "cont.resume(result.cryptoObject?.cipher)" in keys)
        // C1/I1 (the fix wave's call, for Fable): the key-less fallback's authentication is enforced by the Keystore: a
        // key made for it under the bound key's authentication rules, one authenticated operation, then deleted.
        val confirm = src("KeyLock.kt").substringAfter("internal object ConfirmKey {").substringBefore("\n}\n")
        for (needle in listOf(
            "KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT)",
            ".setUserAuthenticationRequired(true)",
            ".setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)",
            ".setInvalidatedByBiometricEnrollment(false)",
        )) assertTrue("ConfirmKey: $needle", needle in confirm)
        val confirmFn = keys.substringAfter("override suspend fun confirm(purpose: Purpose): Confirm {").substringBefore("\n    }\n")
        for (needle in listOf(
            "val authenticated = authenticate(cipher, purpose) ?: return Confirm.REFUSED",
            "if (runCatching { authenticated.doFinal(block) }.isSuccess) Confirm.PASSED else Confirm.UNAVAILABLE",
            "} finally {\n            ConfirmKey.forget()",
        )) assertTrue("confirm: $needle", needle in confirmFn)
        // I4: the launch's "lost" (no prompt): the record here, its Keystore key gone or invalidated, no lock-off record;
        // a lock-off read that fails is no proof.
        val lost = keys.substringAfter("    fun lost(): Boolean {").substringBefore("\n    }\n")
        for (needle in listOf(
            "boundCipher(record) == null",
            "} catch (_: KeyPermanentlyInvalidatedException) {\n            true",
            "plain() == null\n        } catch (_: Exception) {\n            false",
        )) assertTrue("lost: $needle", needle in lost)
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
