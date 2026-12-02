package com.vardrlabs.skipti

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.app.KeyguardManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import android.security.keystore.StrongBoxUnavailableException
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import uniffi.skipti_core.SkiptiKeystore
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume

/**
 * D-269 (decisions 384 to 386): the key-bound app lock. With the lock on, the vault key (born in core, D-66, unchanged)
 * is stored WRAPPED by a Keystore key that needs the person for every use: one authentication (fingerprint, face or the
 * screen lock, through the system prompt with a `CryptoObject`) unwraps it into the in-memory [KeyHolder], every vault
 * open reads it from there ([VaultKeys.forOpen] answers [HeldKeystore] while the key is bound), and the lock closing
 * zeroes the holder. With the lock off the key is stored as before ([LockKeys.plain], the platform keystore).
 *
 * The phone half ([AndroidLockKeys]) sits behind [LockKeys], so the JVM tests drive [KeyLock] (every order, every
 * failure) on a fake; the real Keystore and prompt are proven on a device. iOS's twin follows the same steps.
 */

/** What one authentication of the bound key gave. */
sealed interface Release {
    /** The vault key, unwrapped by the authenticated cipher. The receiver wipes it. */
    class Key(val bytes: ByteArray) : Release

    /** The person cancelled, or the prompt ended without an authentication (a lockout, a dismissed prompt). */
    data object Refused : Release

    /** The bound record or its Keystore key could not be read (never the person's doing). */
    data object Broken : Release

    /** The Keystore key is gone for good: the phone's screen lock was removed or reset. */
    data object Invalidated : Release
}

/** Why a release is asked for (the system prompt's title says it). */
enum class Purpose { UNLOCK, TURN_ON, TURN_OFF }

/** The two places the vault key can be stored, and the one authentication that releases the bound one. */
interface LockKeys {
    /** The key as stored with the lock off (no authentication), or null when there is none. */
    fun plain(): ByteArray?

    /** Stores [key] with the lock off (as before D-269). Durable when it returns. */
    fun storePlain(key: ByteArray)

    /** Deletes the lock-off record (no authentication needed). */
    fun deletePlain()

    /** Whether a bound record exists (the key needs the person). */
    fun isBound(): Boolean

    /** Wraps [key] under a NEW authentication-bound Keystore key and stores the record. Durable when it returns. Needs
     *  no authentication: the [release] that follows is the read-back. */
    fun storeBound(key: ByteArray)

    /** Deletes the bound record and its Keystore key (no authentication needed). */
    fun deleteBound()

    /** One authentication that unwraps the bound key. */
    suspend fun release(purpose: Purpose): Release

    /** D-269 fix wave (I3): whether this phone can use the lock now (a screen lock is set). Without one the bound key
     *  cannot be made or released, and the lock is not available (as at launch): the key stays in today's storage. */
    fun canLock(): Boolean

    /** D-269 fix wave (C1, I1): one authentication that releases NO key, for the two moments the vault key must stay in
     *  today's storage while the lock is closed: a bind that could not be stored (the unlock still opens, never a
     *  lockout while the old record reads), and a vault whose key is missing (the screen that says so, with its erase,
     *  is reached only through the person). Never on the normal path: an unlock of a bound key, or a bind that stored,
     *  is the bound key's own authentication. */
    suspend fun confirm(purpose: Purpose): Confirm
}

/** What [LockKeys.confirm] gave. */
enum class Confirm {
    /** The person authenticated. */
    PASSED,

    /** The person cancelled, or the prompt ended without an authentication. */
    REFUSED,

    /** No authentication could be asked for (no screen lock, or the Keystore made no key to ask with). */
    UNAVAILABLE,
}

/** How a lock operation ended. */
sealed interface LockOutcome {
    data object Opened : LockOutcome
    data object Refused : LockOutcome
    data class Failed(val why: Why) : LockOutcome

    enum class Why {
        /** The Keystore key is gone for good (the screen lock was removed or reset). */
        KEY_INVALIDATED,
        /** The bound record could not be read, and no lock-off record is left to bind again from. */
        KEY_UNREADABLE,
        /** The key could not be wrapped, or the wrapped key did not read back equal: nothing was changed. */
        NOT_PROTECTED,
        /** No vault key is stored to protect. */
        NO_KEY,
    }
}

/**
 * The lock's key steps (decisions 384 to 386), pure over [LockKeys] and a [KeyHolder]. Every step keeps one rule:
 * nothing is deleted until what replaces it has been read back by an authenticated unwrap, so a crash, a cancel or a
 * failure at any point leaves at least one readable copy of the key; a refused or failed authentication changes
 * nothing that matters and never erases (CLAUDE.md 10: never auto-delete user data).
 *
 * The read-back on Android: the bound key is AES-256-GCM, imported into the Keystore with decrypt as its only purpose
 * ([AndroidLockKeys.storeBound]), so wrapping needs no authentication and the ONE authentication a step allows is the
 * unwrap that reads the new record back. A Keystore-generated key needs the person for the wrap as well, which would
 * leave either a second prompt or no read-back before the old record goes.
 */
class KeyLock(
    private val keys: LockKeys,
    private val holder: KeyHolder = KeyHolder.shared,
    /** D-269 fix wave (decisions 397, 398): writes "the notice was answered". Called only once a bound key read back
     *  equal through an authentication (a bind's read-back, or an unlock of a key already bound), never on a refusal,
     *  a failure or the fallback that keeps today's storage. */
    private val answered: () -> Unit = {},
) {
    /**
     * The lock screen's Unlock. [lockOn] is the stored setting; [vaultExists] says whether the ledger's file is there.
     * A bound key is released into the holder (and a lock-off record a step cut short left is settled: deleted when the
     * lock is on, the bound one deleted when it is off). An install whose lock is on but whose key is not yet bound
     * migrates here (decision 386): the key is bound, the one authentication reads it back, and only then is the old
     * record deleted. Decision 398: until the notice is answered the lock screen says so first, so this one
     * authentication both opens and binds.
     *
     * D-269 fix wave: a bind that cannot be made (stored, read back) never keeps the lock closed while the old record
     * reads (C1): the key stays in today's storage and one authentication ([LockKeys.confirm]) opens. A lock-off read
     * that throws is "unreadable", never "no key" (I1). A bound record whose key is gone or broken, with the old record
     * still readable, is deleted and bound again (I3, iOS's A1); without a screen lock the old record simply opens.
     */
    suspend fun unlock(lockOn: Boolean, vaultExists: Boolean = true): LockOutcome {
        if (keys.isBound()) {
            return when (val r = keys.release(Purpose.UNLOCK)) {
                is Release.Key -> try { openWith(r.bytes, lockOn) } finally { KeyHolder.wipe(r.bytes) }
                Release.Refused -> LockOutcome.Refused
                Release.Invalidated -> settleDeadBound(lockOn, LockOutcome.Why.KEY_INVALIDATED)
                Release.Broken -> settleDeadBound(lockOn, LockOutcome.Why.KEY_UNREADABLE)
            }
        }
        // Nothing bound. I1: a read that throws is not "no key" (it may read the next time): fail closed, say so.
        val plain = try {
            keys.plain()
        } catch (_: Exception) {
            return LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE)
        }
        if (plain == null) {
            // Nothing stored at all. No ledger: nothing to protect. A ledger with no key cannot open, and the screen
            // that says so (with its erase) is reached only after an authentication (I1).
            return if (vaultExists) gate(Purpose.UNLOCK) else LockOutcome.Opened
        }
        return try {
            when {
                !lockOn -> LockOutcome.Opened
                // No screen lock: no bound key can be made, and the lock is not available (as at launch).
                !keys.canLock() -> LockOutcome.Opened
                else -> bind(plain, Purpose.UNLOCK, opensAnyway = true) { keys.deletePlain() }
            }
        } finally {
            KeyHolder.wipe(plain)
        }
    }

    /** The bound record cannot be released ([why]). A lock-off record (a step cut short, or the screen-lock rescue)
     *  still holds the key: with the lock on and usable, the dead record goes and the key is bound again (one more
     *  authentication); with the lock off or no screen lock, the dead record goes and the old record opens. Without a
     *  readable old record, fail closed and delete nothing (a read that throws is "unreadable": it is no proof). */
    private suspend fun settleDeadBound(lockOn: Boolean, why: LockOutcome.Why): LockOutcome {
        val plain = try {
            keys.plain()
        } catch (_: Exception) {
            return LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE)
        } ?: return LockOutcome.Failed(why)
        return try {
            runCatching { keys.deleteBound() }
            if (lockOn && keys.canLock()) {
                bind(plain, Purpose.UNLOCK, opensAnyway = true) { keys.deletePlain() }
            } else {
                fromToday(plain, LockOutcome.Opened)
            }
        } finally {
            KeyHolder.wipe(plain)
        }
    }

    /** The App lock page turned the lock on: the key is bound, the one authentication reads it back, [commitOn] stores
     *  the setting, and only then is the lock-off record deleted. Refused or failed: the lock stays off, unchanged.
     *  D-269 fix wave (M2): SKIPTI is unlocked while the prompt is up, so the holder carries the key through it (an open
     *  then reads the record just stored as bound); it is zeroed again when the turn-on does not finish. */
    suspend fun turnOn(commitOn: () -> Unit): LockOutcome {
        if (keys.isBound()) {
            commitOn()
            return LockOutcome.Opened
        }
        val plain = try {
            keys.plain()
        } catch (_: Exception) {
            null
        } ?: return LockOutcome.Failed(LockOutcome.Why.NO_KEY)
        val carried = !holder.isHeld && runCatching { holder.put(plain) }.isSuccess
        var outcome: LockOutcome = LockOutcome.Refused
        try {
            outcome = bind(plain, Purpose.TURN_ON, opensAnyway = false) {
                commitOn()
                keys.deletePlain()
            }
            return outcome
        } finally {
            if (carried && outcome != LockOutcome.Opened) holder.zero()
            KeyHolder.wipe(plain)
        }
    }

    /** The App lock page turned the lock off (after its confirmation): one authentication releases the key, it is
     *  stored as before and read back, [commitOff] stores the setting, then the bound record goes and the holder is
     *  zeroed (with the lock off nothing needs it). Refused or failed: the lock stays on, unchanged. */
    suspend fun turnOff(commitOff: () -> Unit): LockOutcome {
        if (!keys.isBound()) {
            commitOff()
            holder.zero()
            return LockOutcome.Opened
        }
        val released = when (val r = keys.release(Purpose.TURN_OFF)) {
            is Release.Key -> r.bytes
            Release.Refused -> return LockOutcome.Refused
            Release.Invalidated -> return LockOutcome.Failed(LockOutcome.Why.KEY_INVALIDATED)
            Release.Broken -> return LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE)
        }
        try {
            if (holder.isHeld) {
                val held = holder.read()
                val same = sameAs(held, released)
                KeyHolder.wipe(held)
                if (!same) return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
            }
            try {
                val existing = keys.plain()
                if (existing == null) {
                    keys.storePlain(released)
                } else {
                    val same = sameAs(existing, released)
                    KeyHolder.wipe(existing)
                    if (!same) return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
                }
                val back = keys.plain() ?: return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
                val same = sameAs(back, released)
                KeyHolder.wipe(back)
                if (!same) return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
            } catch (_: Exception) {
                return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
            }
            commitOff()
            runCatching { keys.deleteBound() }
            holder.zero()
            return LockOutcome.Opened
        } finally {
            KeyHolder.wipe(released)
        }
    }

    /**
     * The screen lock was removed while SKIPTI held the key (the platform invalidates the bound Keystore key with it,
     * for good): the held key is stored as before so the ledger is not lost with the Keystore key. Answers whether it
     * did. Nothing happens unless the key is bound AND held.
     */
    fun keepWithoutScreenLock(): Boolean {
        if (!keys.isBound() || !holder.isHeld) return false
        val key = holder.read()
        try {
            val existing = keys.plain()
            if (existing == null) keys.storePlain(key) else KeyHolder.wipe(existing)
            val back = keys.plain() ?: return false
            val same = sameAs(back, key)
            KeyHolder.wipe(back)
            if (!same) return false
            keys.deleteBound()
            return true
        } catch (_: Exception) {
            return false
        } finally {
            KeyHolder.wipe(key)
        }
    }

    /** A bound release succeeded with [key]. */
    private fun openWith(key: ByteArray, lockOn: Boolean): LockOutcome {
        val plain = plainOrNull()
        try {
            // M1: a key the holder refuses (not 32 bytes) is an unreadable record, never a crash at every launch.
            try {
                holder.put(key)
            } catch (_: Exception) {
                return LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE)
            }
            // Decision 398: a key already bound read back through the person: the notice counts as answered.
            runCatching { answered() }
            if (plain != null && !sameAs(plain, key)) {
                // Two different keys: never possible by construction. Delete neither; the vault decides (a wrong key
                // fails the open, and the recovery screen says so honestly).
                return LockOutcome.Opened
            }
            if (lockOn) {
                // A delete that fails leaves the old record for the next unlock to settle; the unlock still opens.
                if (plain != null) runCatching { keys.deletePlain() }
            } else {
                // The lock is off but the bound record survived (a turn-off cut short): finish it. The bound record
                // is deleted only once the lock-off one reads back equal; until then the key stays held and bound.
                if (plain == null) {
                    val same = try {
                        keys.storePlain(key)
                        val back = keys.plain()
                        (back != null && sameAs(back, key)).also { back?.let { b -> KeyHolder.wipe(b) } }
                    } catch (_: Exception) {
                        false
                    }
                    if (!same) return LockOutcome.Opened
                }
                runCatching { keys.deleteBound() }
                holder.zero()
            }
            return LockOutcome.Opened
        } finally {
            plain?.let { KeyHolder.wipe(it) }
        }
    }

    /**
     * Binds [plain]: wrap, then the one authentication reads the new record back; only an equal read-back holds the
     * key, marks the notice answered and runs [after] (which deletes the lock-off record). Anything else deletes the new
     * bound record and leaves the old one exactly as it was.
     *
     * [opensAnyway] (the unlock, C1): a bind that could not be made never keeps the lock closed while the old record
     * reads. A read-back of another key followed an authentication, so it opens at once; a store or a read-back that
     * failed opens after one authentication of its own ([gate]). The key then stays in today's storage, the notice
     * unanswered, and the next unlock tries the bind again. The turn-on ([opensAnyway] false) fails instead: SKIPTI is
     * open, and the lock simply stays off.
     *
     * M2: a cancelled coroutine (the page left, the activity made again) deletes the record it stored, unverified.
     */
    private suspend fun bind(plain: ByteArray, purpose: Purpose, opensAnyway: Boolean, after: () -> Unit): LockOutcome {
        try {
            keys.storeBound(plain)
        } catch (_: Exception) {
            runCatching { keys.deleteBound() }
            return if (opensAnyway) fromToday(plain, gate(purpose)) else LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
        }
        val r = try {
            keys.release(purpose)
        } catch (e: CancellationException) {
            runCatching { keys.deleteBound() }
            throw e
        }
        return when (r) {
            is Release.Key -> try {
                val held = sameAs(r.bytes, plain) && runCatching { holder.put(r.bytes) }.isSuccess
                if (!held) {
                    runCatching { keys.deleteBound() }
                    // The person authenticated (the record released a key); the old record still holds the right one.
                    if (opensAnyway) fromToday(plain, LockOutcome.Opened) else LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
                } else {
                    // The key is bound and read back: the notice is answered, and what follows (the setting, the old
                    // record's delete) failing leaves an older state the next unlock settles, never a lost key.
                    runCatching { answered() }
                    runCatching { after() }
                    LockOutcome.Opened
                }
            } finally {
                KeyHolder.wipe(r.bytes)
            }
            Release.Refused -> {
                runCatching { keys.deleteBound() }
                LockOutcome.Refused
            }
            Release.Invalidated, Release.Broken -> {
                runCatching { keys.deleteBound() }
                if (opensAnyway) fromToday(plain, gate(purpose)) else LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
            }
        }
    }

    /** C1 and I1: the key stays in today's storage, and the lock opens only after one authentication that releases no
     *  key. A phone with no screen lock has no lock to ask with (as at launch): it opens. A phone with a screen lock
     *  whose Keystore made nothing to ask with stays closed and says nothing was changed (the next tap tries again). */
    private suspend fun gate(purpose: Purpose): LockOutcome = when (keys.confirm(purpose)) {
        Confirm.PASSED -> LockOutcome.Opened
        Confirm.REFUSED -> LockOutcome.Refused
        Confirm.UNAVAILABLE -> if (keys.canLock()) LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED) else LockOutcome.Opened
    }

    /** Verification (5): the lock opens with the key in today's storage. A bound leftover whose delete failed (a
     *  prefs commit that did not land) still reads as bound, so every open would ask the empty holder (NOT_HELD) and
     *  land on the recovery screen, with its erase, while the old record reads. The old key is held instead, so the
     *  opens read it until the next unlock settles the leftover. */
    private fun fromToday(plain: ByteArray, outcome: LockOutcome): LockOutcome {
        if (outcome != LockOutcome.Opened || !keys.isBound()) return outcome
        return if (runCatching { holder.put(plain) }.isSuccess) outcome else LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE)
    }

    private fun plainOrNull(): ByteArray? = try {
        keys.plain()
    } catch (_: Exception) {
        null
    }

    private fun sameAs(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)
}

/**
 * D-269 (decision 385): the paths that would open the vault with nobody present ([SkiptiMessagingService]) wait while
 * the key is bound and not held. A new FCM token is kept in [PendingToken] (a push address, already sent to Google) and
 * written at the unlock; an approved push is not read now (the unlock's front reads the approval again).
 */
object LockedPaths {
    fun newToken(token: String, waits: Boolean, pending: PendingToken.Store, deliver: (String) -> Unit) {
        if (waits) pending.put(token) else deliver(token)
    }

    fun approvedPush(waits: Boolean, read: () -> Unit) {
        if (!waits) read()
    }
}

/** The one pending FCM token, outside the vault (decision 385). */
object PendingToken {
    interface Store {
        fun get(): String?
        fun put(token: String)
        fun clear()
    }

    private const val PREFS = "skipti-push-pending"
    private const val KEY = "token"

    class Prefs(context: Context) : Store {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        override fun get(): String? = prefs.getString(KEY, null)
        override fun put(token: String) { prefs.edit().putString(KEY, token).commit() }
        override fun clear() { prefs.edit().remove(KEY).commit() }
    }

    /** At the unlock: the waiting token is delivered, then forgotten; a delivery that throws keeps it for the next. */
    fun flush(store: Store, deliver: (String) -> Unit) {
        val token = store.get() ?: return
        deliver(token)
        store.clear()
    }
}

/** The bound record's storage: app-private preferences, the record is `b64(iv):b64(sealed)`. No API level needed, so
 *  [VaultKeys] may read whether a key is bound on any phone (it never is below Android 11). */
object BoundRecord {
    const val PREFS = "skipti-vault-key-bound"
    const val SEALED = "sealed-dek"
    const val ALIAS = "com.vardrlabs.skipti.vaultkey.bound"

    class Sealed(val iv: ByteArray, val sealed: ByteArray)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun present(context: Context): Boolean = prefs(context).contains(SEALED)

    fun read(context: Context): Sealed? {
        val parts = prefs(context).getString(SEALED, null)?.split(":") ?: return null
        if (parts.size != 2) return null
        return runCatching { Sealed(unb64(parts[0]), unb64(parts[1])) }.getOrNull()
    }

    /** Writes the record durably and reads it back; throws when either fails. */
    fun write(context: Context, iv: ByteArray, sealed: ByteArray) {
        val text = b64(iv) + ":" + b64(sealed)
        check(prefs(context).edit().putString(SEALED, text).commit()) { "the bound record was not written" }
        check(prefs(context).getString(SEALED, null) == text) { "the bound record did not read back" }
    }

    /** Deletes the record and the Keystore key (neither needs authentication). */
    fun erase(context: Context) {
        prefs(context).edit().clear().commit()
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }

    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
    private fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)
}

/**
 * D-269 fix wave (C1, I1): the key [AndroidLockKeys.confirm] asks with. A fresh AES-256-GCM key GENERATED in the
 * Keystore under the bound key's authentication rules (every use needs the person: `setUserAuthenticationRequired`,
 * `setUserAuthenticationParameters(0, BIOMETRIC_STRONG or DEVICE_CREDENTIAL)`), used for ONE encryption that the
 * Keystore performs only after the system prompt authenticated it, then deleted. The prompt's result counts only when it
 * hands back the very cipher built over this Keystore key ([AndroidLockKeys] `authenticate`, `=== cipher`), so the
 * fallback's authentication rests on the Keystore performing that operation: a hooked callback can still claim a
 * success, but it cannot make this cipher's operation succeed without a real authentication, and a substituted
 * software cipher is refused. The one system prompt in the app keeps its `CryptoObject` (CodeQL #16). It protects nothing by itself: the vault key stays in today's storage on
 * exactly these paths (a bind that could not be stored, a ledger with no key), which is what C1 asks for. Fable reviews
 * it (the review called this shape a presence key; here it is never on the normal path).
 */
@RequiresApi(30)
internal object ConfirmKey {
    const val ALIAS = "com.vardrlabs.skipti.vaultkey.confirm"

    /** A new key and its cipher, ready for the prompt. Throws when the Keystore cannot make one (no screen lock). */
    fun make(): Cipher {
        forget()
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                .setInvalidatedByBiometricEnrollment(false)
                .build(),
        )
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, gen.generateKey()) }
    }

    fun forget() {
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }
}

/**
 * The phone's half: the bound record under an AES-256-GCM Keystore key that needs the person for every use
 * (`setUserAuthenticationRequired(true)`, `setUserAuthenticationParameters(0, BIOMETRIC_STRONG or DEVICE_CREDENTIAL)`,
 * `setInvalidatedByBiometricEnrollment(false)`: a new fingerprint never locks anyone out, the screen lock still
 * releases it), in StrongBox where the phone has one, else the TEE; the system [BiometricPrompt] with a `CryptoObject`
 * releases it. [plainKeys] is the platform keystore (the lock-off storage), from [VaultKeys.platform].
 *
 * The Keystore key is IMPORTED with decrypt as its only purpose: a fresh random AES key wraps the vault key in
 * software, goes into the Keystore, and its bytes are wiped. Nothing is exposed that was not already in memory (the
 * vault key itself is in memory while it is wrapped); what it buys is that wrapping needs no authentication, so the one
 * authentication of a step is the unwrap that reads the new record back before the old one is deleted.
 * `SecretKeySpec` keeps its own copy of the wrapping key's bytes, which nothing can wipe (the JVM's limit, as
 * [KeyHolder] states).
 */
@RequiresApi(30)
class AndroidLockKeys(private val context: Context, private val plainKeys: SkiptiKeystore) : LockKeys {
    private companion object {
        const val GCM_TAG_BITS = 128
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val AUTHENTICATORS =
            BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    }

    override fun plain(): ByteArray? = plainKeys.load()

    override fun storePlain(key: ByteArray) = plainKeys.provision(key)

    override fun deletePlain() = plainKeys.destroy()

    override fun isBound(): Boolean = BoundRecord.present(context)

    override fun canLock(): Boolean = (context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isDeviceSecure

    override fun storeBound(key: ByteArray) {
        // M1: only a vault key's length is ever wrapped (iOS's twin refuses the same).
        require(key.size == KeyHolder.KEY_LENGTH) { KeyHolder.WRONG_LENGTH }
        deleteBound()
        val wrapping = ByteArray(32).also { SecureRandom().nextBytes(it) }
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(wrapping, "AES"))
            val sealed = cipher.doFinal(key)
            importKey(wrapping)
            BoundRecord.write(context, cipher.iv, sealed)
        } finally {
            KeyHolder.wipe(wrapping)
        }
    }

    override fun deleteBound() = BoundRecord.erase(context)

    override suspend fun release(purpose: Purpose): Release {
        val record = BoundRecord.read(context) ?: return Release.Broken
        val cipher = try {
            boundCipher(record)
        } catch (_: KeyPermanentlyInvalidatedException) {
            return Release.Invalidated
        } catch (_: Exception) {
            return Release.Broken
        } ?: return Release.Invalidated // I3: the record is here and its Keystore key is gone (deleted with the screen lock)
        val authenticated = authenticate(cipher, purpose) ?: return Release.Refused
        return try {
            val key = authenticated.doFinal(record.sealed)
            if (key.size == KeyHolder.KEY_LENGTH) Release.Key(key) else Release.Broken.also { KeyHolder.wipe(key) }
        } catch (_: Exception) {
            Release.Broken
        }
    }

    /** The cipher that unwraps [record] once authenticated, or null when the Keystore no longer has its key. Throws
     *  [KeyPermanentlyInvalidatedException] when the key is there but invalidated (no prompt is needed to find out). */
    private fun boundCipher(record: BoundRecord.Sealed): Cipher? {
        val key = keyStore().getKey(BoundRecord.ALIAS, null) as? SecretKey ?: return null
        return Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, record.iv))
        }
    }

    /** C1 and I1 ([ConfirmKey]): one authentication with a key made for it, enforced by the Keystore, then forgotten. */
    override suspend fun confirm(purpose: Purpose): Confirm {
        if (!canLock()) return Confirm.UNAVAILABLE
        val cipher = try {
            ConfirmKey.make()
        } catch (_: Exception) {
            ConfirmKey.forget()
            return Confirm.UNAVAILABLE
        }
        try {
            val authenticated = authenticate(cipher, purpose) ?: return Confirm.REFUSED
            val block = ByteArray(16).also { SecureRandom().nextBytes(it) }
            // The Keystore performs this only for an authentication made just now: a failure is no authentication.
            return if (runCatching { authenticated.doFinal(block) }.isSuccess) Confirm.PASSED else Confirm.UNAVAILABLE
        } finally {
            ConfirmKey.forget()
        }
    }

    /** I4 (decision 395, the twin of iOS's `lost()`): at a launch, before any prompt: the key was bound, its Keystore
     *  key is gone or invalidated (the screen lock was removed while SKIPTI did not hold it), and no lock-off record is
     *  left. A lock-off read that fails is no proof the key is gone. */
    fun lost(): Boolean {
        val record = BoundRecord.read(context) ?: return false
        val dead = try {
            boundCipher(record) == null
        } catch (_: KeyPermanentlyInvalidatedException) {
            true
        } catch (_: Exception) {
            false
        }
        if (!dead) return false
        return try {
            plain() == null
        } catch (_: Exception) {
            false
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Imports [wrapping] as the bound key: StrongBox first where the phone has it, the TEE when StrongBox refuses.
     *  D-269 fix wave (M4): StrongBox is tried wherever the phone says it has one (the lock runs from Android 11; the
     *  feature and the builder flag exist since 9), and ANY StrongBox failure falls back to the TEE, not only a
     *  [StrongBoxUnavailableException]: a StrongBox quirk must never keep the lock from binding. */
    private fun importKey(wrapping: ByteArray) {
        val ks = keyStore()
        val entry = KeyStore.SecretKeyEntry(SecretKeySpec(wrapping, "AES"))
        val strongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        if (strongBox) {
            try {
                ks.setEntry(BoundRecord.ALIAS, entry, protection(strongBox = true))
                return
            } catch (_: Exception) {
                // Refused by StrongBox ([StrongBoxUnavailableException] or any other failure): the TEE below.
                runCatching { ks.deleteEntry(BoundRecord.ALIAS) }
            }
        }
        ks.setEntry(BoundRecord.ALIAS, entry, protection(strongBox = false))
    }

    private fun protection(strongBox: Boolean): KeyProtection = KeyProtection.Builder(KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setUserAuthenticationRequired(true)
        .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        .setInvalidatedByBiometricEnrollment(false)
        .apply { if (strongBox) setIsStrongBoxBacked(true) }
        .build()

    /** The system prompt with the cipher as its `CryptoObject`: that same cipher once authenticated, or null when it
     *  ended without one or the result carried any other cipher. A face or finger that does not match is not terminal (the prompt says so and stays); only an error
     *  ends it. */
    private suspend fun authenticate(cipher: Cipher, purpose: Purpose): Cipher? = suspendCancellableCoroutine { cont ->
        val prompt = BiometricPrompt.Builder(context)
            .setTitle(AppLockCopy.promptTitle(purpose))
            .setAllowedAuthenticators(AUTHENTICATORS)
            .build()
        val cancel = CancellationSignal()
        cont.invokeOnCancellation { cancel.cancel() }
        prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher),
            cancel,
            context.mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    // Verification (1): only the cipher built here over the Keystore key counts. A result carrying any
                    // other cipher (a hooked callback handing back a software one) is no authentication.
                    if (cont.isActive) cont.resume(result.cryptoObject?.cipher?.takeIf { it === cipher })
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (cont.isActive) cont.resume(null)
                }
            },
        )
    }
}
