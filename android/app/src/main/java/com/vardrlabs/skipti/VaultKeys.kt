package com.vardrlabs.skipti

import uniffi.skipti_core.SkiptiKeystore
import uniffi.skipti_core.StoreException

/**
 * D-269 (decisions 384 to 386): the ONE place the app gets the keystore for its vault. Every vault open goes through
 * [VaultGate.open], which asks [forOpen]; every erase asks [forErase]. Nothing else in the app makes an
 * [AndroidKeystore] (a source guard in KeyLockTest counts it), so a test can put a fake behind every open path by
 * swapping [platform], and the key-bound lock (Task 2) changes only [forOpen].
 *
 * Today both answer with the platform keystore, so the app behaves exactly as before. JVM tests still pass their own
 * open to `LedgerStore(path) { ... }`; this seam is the same shape as iOS's `VaultKeys` (VaultKeys.swift), so both shells
 * read alike.
 */
object VaultKeys {
    /** The platform keystore for a vault path: the Android Keystore wrapping the vault key. A test swaps it for its own
     *  vault path only and keeps the previous provider for every other path. */
    @Volatile
    var platform: (String) -> SkiptiKeystore = { _ -> AndroidKeystore(VaultGate.appContext()) }

    /** What a vault open reads its key from. Today the platform keystore itself. */
    fun forOpen(path: String): SkiptiKeystore = platform(path)

    /** What an erase destroys: always the platform keystore, held key or not (deleting the entry needs no
     *  authentication, so an erase works while the lock is closed). */
    fun forErase(path: String): SkiptiKeystore = platform(path)
}

/**
 * D-269 (decision 384): the unwrapped vault key while the app is unlocked, in memory only, in one buffer. Not used to
 * gate anything yet (the platform keystore still answers every open); [HeldKeystore] is how the key-bound lock will
 * read it. iOS's twin is `KeyHolder` in VaultKeys.swift.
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
 * D-269 (decision 384): a keystore that answers from a [KeyHolder], for the key-bound lock's opens (Task 2). Not wired
 * into [VaultKeys] yet. It never makes or stores a key: keys are born in core (D-66) and provisioned through the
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
