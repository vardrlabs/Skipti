package com.vardrlabs.skipti

import android.content.Context
import java.io.File

/**
 * D-269 (decision 385): the launch flags read from the vault before the lock decides (whether this phone launched
 * before and whether the welcome is pending: `readVault` / `readWelcome` in AppRoot.kt, then `goOn`'s
 * `AppLock.launch`), plus decision 385's "whether an account exists" and the owed push token delete iOS's launch also
 * reads, mirrored as booleans outside the vault, so a key-bound lock can decide without opening it. D-269 Task 2: on
 * Android the launch decides from the vault file and the bound record (AppLockRules.launchedBefore says why the
 * launched mirror can only confirm the file under decision 394); [seed] rewrites every mirror after each launch's open.
 *
 * The vault stays the truth: the mirror is written only after a vault write of one of these keys succeeded
 * ([LedgerStore.rawKvSet], the only writer of these keys), and forgotten when the vault is erased ([LedgerErase.erase]).
 * Booleans only: never the owner's uid or any other vault value. iOS's twin is LaunchMirror.swift; it mirrors a fifth
 * flag, the signed-in mark, which Android does not have (decision 117 is iOS's Firebase gate).
 */
enum class LaunchFlag(val prefKey: String, val vaultKey: String) {
    LAUNCHED_BEFORE("launch-mirror/launched-before", LAUNCHED_KEY),
    HAS_ACCOUNT("launch-mirror/has-account", Account.OWNER_KEY),
    WELCOME_PENDING("launch-mirror/welcome-pending", WelcomeGate.PENDING_KEY),
    DELETE_OWED("launch-mirror/delete-owed", Push.DELETE_OWED_KEY),
    ;

    /** The boolean a vault value mirrors to, read exactly as the shell reads it. */
    fun mirrored(value: ByteArray): Boolean = when (this) {
        WELCOME_PENDING -> value.contentEquals(byteArrayOf(1))
        LAUNCHED_BEFORE, HAS_ACCOUNT, DELETE_OWED -> value.isNotEmpty()
    }

    companion object {
        fun of(vaultKey: String): LaunchFlag? = entries.firstOrNull { it.vaultKey == vaultKey }
    }
}

class LaunchMirror(val store: Store, vaultPath: String) {
    /** Where the booleans live: SharedPreferences in the app, a map in the JVM tests. */
    interface Store {
        fun get(key: String): Boolean?
        fun put(key: String, value: Boolean)
        fun remove(key: String)
    }

    /** The app's own preferences file (plain, app-private; `allowBackup` is false). */
    class Prefs(context: Context) : Store {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        override fun get(key: String): Boolean? = if (prefs.contains(key)) prefs.getBoolean(key, false) else null
        override fun put(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).commit() }
        override fun remove(key: String) { prefs.edit().remove(key).commit() }
    }

    val vaultPath: String = normal(vaultPath)

    /** The mirrored value, null when absent. */
    fun read(flag: LaunchFlag): Boolean? = store.get(flag.prefKey)

    private fun set(flag: LaunchFlag, value: Boolean?) {
        if (value == null) store.remove(flag.prefKey) else store.put(flag.prefKey, value)
    }

    companion object {
        const val PREFS = "skipti-launch-mirror"

        @Volatile private var app: LaunchMirror? = null
        private val attached = mutableListOf<LaunchMirror>()

        /** The app's vault and preferences, made on first use from the context VaultGate holds (null without one: a
         *  JVM test that never set it has no app mirror). */
        private fun app(): LaunchMirror? {
            app?.let { return it }
            val context = runCatching { VaultGate.appContext() }.getOrNull() ?: return null
            return synchronized(this) {
                app ?: LaunchMirror(Prefs(context), CloudSync.vaultPathOf(context)).also { app = it }
            }
        }

        /** A test's own mirror (its own vault path and store), beside the app's. */
        fun attach(mirror: LaunchMirror) = synchronized(attached) { attached.add(mirror) }

        fun detach(mirror: LaunchMirror) = synchronized(attached) { attached.removeAll { it === mirror } }

        /** The mirror of the vault at [path], null for any other vault (a test's, an export's). */
        fun mirrorFor(path: String): LaunchMirror? {
            val normal = normal(path)
            synchronized(attached) { attached.firstOrNull { it.vaultPath == normal }?.let { return it } }
            return app()?.takeIf { it.vaultPath == normal }
        }

        /** After a vault write of [key] succeeded: a mirrored key's mirror follows the value written. */
        fun follow(path: String, key: String, value: ByteArray) {
            val flag = LaunchFlag.of(key) ?: return
            mirrorFor(path)?.set(flag, flag.mirrored(value))
        }

        /** D-269 Task 2 (decisions 386, 394): the vault opened at a launch, so every flag's mirror is rewritten from it:
         *  an install from before the mirrors gets them at its first launch after the update, and a mirror a crash left
         *  one write behind is repaired. A vault value that is absent removes the mirror; a read that fails leaves that
         *  flag's mirror as it was. */
        fun seed(path: String, read: (String) -> ByteArray?) {
            val mirror = mirrorFor(path) ?: return
            for (flag in LaunchFlag.entries) {
                val value = try {
                    read(flag.vaultKey)
                } catch (_: Exception) {
                    continue
                }
                mirror.set(flag, value?.let { flag.mirrored(it) })
            }
        }

        /** The vault at [vaultPath] was erased: every flag of it is forgotten (absent, as on a new install). */
        fun forget(vaultPath: String) {
            val mirror = mirrorFor(vaultPath) ?: return
            for (flag in LaunchFlag.entries) mirror.set(flag, null)
        }

        private fun normal(path: String): String = File(path).absoluteFile.normalize().path
    }
}
