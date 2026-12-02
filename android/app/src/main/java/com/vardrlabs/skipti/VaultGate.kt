package com.vardrlabs.skipti

import uniffi.skipti_core.SkiptiVault

/**
 * The serialisation gate around SkiptiVault.open: iOS's VaultGate ported
 * one-to-one (D-60). skrin's open runs the schema migration AND the
 * database-key provisioning window; neither interleaves safely with itself
 * (two concurrent fresh opens can both run schema_v1.sql and the loser dies,
 * or two keys get provisioned and one vault strand). One process-wide lock
 * across the WHOLE open; after it returns, vault-internal transactions guard
 * live handles. Every app call site MUST go through here.
 */
object VaultGate {
    private val lock = Object()

    /** D-269: the keystore comes from [VaultKeys.forOpen] (the Android Keystore today), so a test reaches every open
     *  path through one seam; nothing in the app makes its own keystore (KeyLockTest counts it). */
    fun open(path: String): SkiptiVault {
        val keystore = VaultKeys.forOpen(path)
        return synchronized(lock) { SkiptiVault.open(path, keystore) }
    }

    // set by SkiptiApp.onCreate, no global context grab anywhere else.
    @Volatile lateinit var appContextRef: android.content.Context

    internal fun appContext(): android.content.Context = appContextRef.applicationContext
}
