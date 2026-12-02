package com.vardrlabs.skipti

import uniffi.skipti_core.SkiptiKeystore
import uniffi.skipti_core.StoreException

/**
 * D-269 (decisions 384 to 386): the ONE place the app gets the keystore for its vault. Every vault open goes through
 * [VaultGate.open], which asks [forOpen]; every erase asks [forErase]. Nothing else in the app makes an
 * [AndroidKeystore] (a source guard in KeyLockTest counts it), so a test can put a fake behind every open path by
 * swapping [platform], and the key-bound lock (Task 2) changes only [forOpen].
 *
 * D-269 Task 2: [forOpen] answers the held key while the vault key is bound ([bound]); [forErase] removes every copy.
 * JVM tests still pass their own open to `LedgerStore(path) { ... }`; this seam is the same shape as iOS's `VaultKeys`
 * (VaultKeys.swift), so both shells read alike.
 */
object VaultKeys {
    /** The platform keystore for a vault path: the Android Keystore wrapping the vault key with no authentication (the
     *  lock-off storage). A test swaps it for its own vault path only and keeps the previous provider for every other
     *  path. D-269 Task 2 (Task 1's review): internal, so nothing outside the app module can reroute the key. */
    @Volatile
    internal var platform: (String) -> SkiptiKeystore = { _ -> AndroidKeystore(VaultGate.appContext()) }

    /** D-269 Task 2 (decision 384): whether the vault key at a path is stored BOUND (the lock is on and the key needs the
     *  person). Only the app's own vault can be bound; a test swaps it for its own path. */
    @Volatile
    internal var bound: (String) -> Boolean = { path -> appContextFor(path)?.let { BoundRecord.present(it) } ?: false }

    /** D-269 Task 2: what an erase removes beside the platform keystore's entry: the bound record and its Keystore key,
     *  and the pending FCM token (nothing of the erased ledger stays); since the fix wave also the notice flag. None
     *  needs authentication. */
    @Volatile
    internal var eraseBound: (String) -> Unit = { path ->
        appContextFor(path)?.let {
            BoundRecord.erase(it)
            PendingToken.Prefs(it).clear()
            // D-269 fix wave (decision 398 with 394's rule): the notice answered for this ledger goes with it.
            it.getSharedPreferences(AppLock.PREFS, android.content.Context.MODE_PRIVATE).edit()
                .remove(AppLock.NOTICE_KEY).commit()
        }
    }

    /** What a vault open reads its key from: while the key is bound, ONLY the in-memory holder (filled by one
     *  authentication at the unlock, zeroed when the lock closes: it throws while empty, so a locked open fails closed);
     *  otherwise the platform keystore, as before. */
    fun forOpen(path: String): SkiptiKeystore = if (bound(path)) HeldKeystore(KeyHolder.shared) else platform(path)

    /** What an erase destroys: the platform keystore's entry, the bound record and its key, and the held key, whatever
     *  the lock's state (deleting needs no authentication, so an erase works while the lock is closed). Every part is
     *  tried; the first failure is thrown after the rest ran. */
    fun forErase(path: String): SkiptiKeystore = ErasingKeystore(platform(path)) {
        var first: Throwable? = null
        try {
            eraseBound(path)
        } catch (e: Throwable) {
            first = e
        }
        KeyHolder.shared.zero()
        first?.let { throw it }
    }

    /** The vault at [path] cannot open without the person now: its key is bound and not held (the lock is closed, or no
     *  unlock has happened in this process). The no-user paths wait on it (decision 385). */
    fun needsUser(path: String): Boolean = bound(path) && !KeyHolder.shared.isHeld

    /** The app's context when [path] is the app's own vault, else null (a test's vault, or no context on the JVM). */
    private fun appContextFor(path: String): android.content.Context? {
        val context = runCatching { VaultGate.appContext() }.getOrNull() ?: return null
        val app = java.io.File(CloudSync.vaultPathOf(context)).absoluteFile.normalize()
        return context.takeIf { java.io.File(path).absoluteFile.normalize() == app }
    }
}

/** D-269 Task 2: the erase's keystore. Loads like the platform keystore (an erase never opens the vault); its destroy
 *  removes the platform entry, then runs [alsoDestroy] (the bound record, the held key) even when the first failed. */
class ErasingKeystore(private val platform: SkiptiKeystore, private val alsoDestroy: () -> Unit) : SkiptiKeystore {
    override fun provision(key: ByteArray) = platform.provision(key)

    override fun load(): ByteArray? = platform.load()

    override fun destroy() {
        try {
            platform.destroy()
        } finally {
            alsoDestroy()
        }
    }
}

/**
 * D-269 (decision 384): the unwrapped vault key while the app is unlocked, in memory only, in one buffer. Filled by
 * [KeyLock] after one authentication, read through [HeldKeystore] by every open while the key is bound, zeroed when the
 * lock closes ([AppLock]). iOS's twin is `KeyHolder` in VaultKeys.swift.
 *
 * [read] fails closed: a holder that holds nothing (never filled, or zeroed) THROWS. It never answers an empty key,
 * and never null (null would make skrin provision a new key, which [HeldKeystore] refuses anyway).
 *
 * What zeroing can and cannot promise on the JVM: [zero] overwrites this holder's own array in place (`fill(0)`); the
 * array is allocated once, written in place and never handed out. It cannot reach copies made elsewhere: the array a
 * caller passed to [put], the copy [read] returns (handed to UniFFI, which lowers it into a RustBuffer for core; core
 * zeroes its own `VaultKey`, D-236), SQLCipher's copy inside an open connection, copies the garbage collector made when
 * it moved the array, JIT registers, or memory the OS swapped. Nothing is locked into RAM. A memory dump of a running,
 * unlocked app is outside the threat model (decision 384; A6/A7 assume a locked or stolen phone).
 */
class KeyHolder {
    companion object {
        val shared = KeyHolder()
        const val KEY_LENGTH = 32
        /** Why a read of an empty holder fails (a `StoreException.Keystore`, as iOS's `StoreError.Keystore`). */
        const val NOT_HELD = "the vault key is not held: SKIPTI is locked"
        const val WRONG_LENGTH = "a held vault key must be 32 bytes"

        /** Overwrites [buffer] in place. */
        fun wipe(buffer: ByteArray) = buffer.fill(0)
    }

    /** The one buffer. Written only in place and never reassigned or handed out. */
    private val bytes = ByteArray(KEY_LENGTH)
    private var held = false

    val isHeld: Boolean
        @Synchronized get() = held

    /** Holds [key] (exactly 32 bytes; anything else throws and leaves the holder as it was). */
    @Synchronized
    fun put(key: ByteArray) {
        if (key.size != KEY_LENGTH) throw StoreException.Keystore(WRONG_LENGTH)
        key.copyInto(bytes)
        held = true
    }

    /** A copy of the held key for one open. Throws when nothing is held (fails closed). */
    @Synchronized
    fun read(): ByteArray {
        if (!held) throw StoreException.Keystore(NOT_HELD)
        return bytes.copyOf()
    }

    /** Overwrites the held bytes in place, then forgets them. Idempotent: zeroing an empty holder is a no-op. */
    @Synchronized
    fun zero() {
        wipe(bytes)
        held = false
    }

    /** For the tests only: a fresh copy of the raw buffer as it stands, held or not (proves [zero] overwrote it). */
    @Synchronized
    internal fun storageSnapshot(): ByteArray = bytes.copyOf()
}

/**
 * D-269 (decision 384): a keystore that answers from a [KeyHolder]: [VaultKeys.forOpen] answers it while the key is
 * bound. It never makes or stores a key: keys are born in core (D-66) and provisioned through the
 * platform keystore, so [provision] refuses; [destroy] zeroes the holder (the platform entry is [VaultKeys.forErase]'s).
 */
class HeldKeystore(val holder: KeyHolder = KeyHolder.shared) : SkiptiKeystore {
    companion object {
        const val REFUSES_PROVISION = "a held key is never provisioned: keys are made in core and kept by the platform"
    }

    override fun provision(key: ByteArray) = throw StoreException.Keystore(REFUSES_PROVISION)

    override fun load(): ByteArray? = holder.read()

    override fun destroy() = holder.zero()
}
