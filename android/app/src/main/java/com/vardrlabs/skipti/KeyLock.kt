package com.vardrlabs.skipti

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import android.security.keystore.StrongBoxUnavailableException
import androidx.annotation.RequiresApi
import kotlinx.coroutines.suspendCancellableCoroutine
import uniffi.skipti_core.SkiptiKeystore
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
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
class KeyLock(private val keys: LockKeys, private val holder: KeyHolder = KeyHolder.shared) {
    /**
     * The lock screen's Unlock. [lockOn] is the stored setting. A bound key is released into the holder (and a
     * lock-off record a step cut short left is settled: deleted when the lock is on, the bound one deleted when it is
     * off). An install whose lock is on but whose key is not yet bound migrates here (decision 386): the key is bound,
     * the one authentication reads it back, and only then is the old record deleted.
     */
    suspend fun unlock(lockOn: Boolean): LockOutcome {
        if (keys.isBound()) {
            return when (val r = keys.release(Purpose.UNLOCK)) {
                is Release.Key -> try { openWith(r.bytes, lockOn) } finally { KeyHolder.wipe(r.bytes) }
                Release.Refused -> LockOutcome.Refused
                Release.Invalidated -> LockOutcome.Failed(LockOutcome.Why.KEY_INVALIDATED)
                Release.Broken -> {
                    // The bound record cannot be read. A lock-off record left by a step cut short still holds the key:
                    // bind again from it (one more authentication). Without one, fail closed and delete nothing.
                    val plain = plainOrNull() ?: return LockOutcome.Failed(LockOutcome.Why.KEY_UNREADABLE)
                    try {
                        if (lockOn) {
                            keys.deleteBound()
                            bind(plain, Purpose.UNLOCK) { keys.deletePlain() }
                        } else {
                            // The lock is off and the old record reads: the bound one is a leftover.
                            keys.deleteBound()
                            LockOutcome.Opened
                        }
                    } finally {
                        KeyHolder.wipe(plain)
                    }
                }
            }
        }
        // Nothing bound. With nothing stored either there is no key to release (no vault yet).
        val plain = plainOrNull() ?: return LockOutcome.Opened
        return try {
            if (lockOn) bind(plain, Purpose.UNLOCK) { keys.deletePlain() } else LockOutcome.Opened
        } finally {
            KeyHolder.wipe(plain)
        }
    }

    /** The App lock page turned the lock on: the key is bound, the one authentication reads it back, [commitOn] stores
     *  the setting, and only then is the lock-off record deleted. Refused or failed: the lock stays off, unchanged. */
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
        return try {
            bind(plain, Purpose.TURN_ON) {
                commitOn()
                keys.deletePlain()
            }
        } finally {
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
                val existing = plainOrNull()
                if (existing == null) {
                    keys.storePlain(released)
                } else {
                    val same = sameAs(existing, released)
                    KeyHolder.wipe(existing)
                    if (!same) return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
                }
                val back = plainOrNull() ?: return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
                if (!sameAs(back, released)) return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
            } catch (_: Exception) {
                return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
            }
            commitOff()
            keys.deleteBound()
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
            val existing = plainOrNull()
            if (existing == null) keys.storePlain(key) else KeyHolder.wipe(existing)
            val back = plainOrNull() ?: return false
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
            holder.put(key)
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
                        val back = plainOrNull()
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

    /** Binds [plain]: wrap, then the one authentication reads the new record back; only an equal read-back holds the
     *  key and runs [after] (which deletes the lock-off record). Anything else deletes the new bound record and leaves
     *  the old one exactly as it was. */
    private suspend fun bind(plain: ByteArray, purpose: Purpose, after: () -> Unit): LockOutcome {
        try {
            keys.storeBound(plain)
        } catch (_: Exception) {
            runCatching { keys.deleteBound() }
            return LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
        }
        return when (val r = keys.release(purpose)) {
            is Release.Key -> try {
                if (!sameAs(r.bytes, plain)) {
                    keys.deleteBound()
                    LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
                } else {
                    holder.put(r.bytes)
                    // The key is bound and read back: what follows (the setting, the old record's delete) failing
                    // leaves an older state the next unlock settles, never a lost key.
                    runCatching { after() }
                    LockOutcome.Opened
                }
            } finally {
                KeyHolder.wipe(r.bytes)
            }
            Release.Refused -> {
                keys.deleteBound()
                LockOutcome.Refused
            }
            Release.Invalidated, Release.Broken -> {
                keys.deleteBound()
                LockOutcome.Failed(LockOutcome.Why.NOT_PROTECTED)
            }
        }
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

    override fun storeBound(key: ByteArray) {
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
            val key = keyStore().getKey(BoundRecord.ALIAS, null) as? SecretKey ?: return Release.Broken
            Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, record.iv))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            return Release.Invalidated
        } catch (_: Exception) {
            return Release.Broken
        }
        val authenticated = authenticate(cipher, purpose) ?: return Release.Refused
        return try {
            Release.Key(authenticated.doFinal(record.sealed))
        } catch (_: Exception) {
            Release.Broken
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Imports [wrapping] as the bound key: StrongBox first where the phone has it, the TEE when StrongBox refuses. */
    private fun importKey(wrapping: ByteArray) {
        val ks = keyStore()
        val entry = KeyStore.SecretKeyEntry(SecretKeySpec(wrapping, "AES"))
        val strongBox = Build.VERSION.SDK_INT >= 31 &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        if (strongBox) {
            try {
                ks.setEntry(BoundRecord.ALIAS, entry, protection(strongBox = true))
                return
            } catch (e: Exception) {
                if (!refusedByStrongBox(e)) throw e
                runCatching { ks.deleteEntry(BoundRecord.ALIAS) }
            }
        }
        ks.setEntry(BoundRecord.ALIAS, entry, protection(strongBox = false))
    }

    private fun refusedByStrongBox(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(8).any { it is StrongBoxUnavailableException }

    private fun protection(strongBox: Boolean): KeyProtection = KeyProtection.Builder(KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setUserAuthenticationRequired(true)
        .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
        .setInvalidatedByBiometricEnrollment(false)
        .apply { if (strongBox && Build.VERSION.SDK_INT >= 31) setIsStrongBoxBacked(true) }
        .build()

    /** The system prompt with the cipher as its `CryptoObject`: the authenticated cipher, or null when it ended
     *  without one. A face or finger that does not match is not terminal (the prompt says so and stays); only an error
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
                    if (cont.isActive) cont.resume(result.cryptoObject?.cipher)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (cont.isActive) cont.resume(null)
                }
            },
        )
    }
}
