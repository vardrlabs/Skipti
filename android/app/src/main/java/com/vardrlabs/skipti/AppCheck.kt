package com.vardrlabs.skipti

import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.AppCheckProviderFactory
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * D-273 (decisions 270, 405; ADR-0044): Firebase App Check, in monitoring mode. A signed-in phone proves to SKIPTI's
 * cloud that it runs the genuine app on a genuine device, through Google's Play Integrity.
 *
 * Review I2 (the fix wave): Android configures Firebase at EVERY launch (AppRoot), account or not, so App Check is NOT
 * installed there. It is installed by [attach] only when an account attaches: the sign-in once the vault keeps the
 * account ([Account.signIn]), a launch or return to the front with an account signed in ([CloudSync.appIsActive]),
 * and a Function call (which needs a signed-in account; [CloudFunctions.callJson]). A no-account launch installs no
 * provider, so nothing can ask Play Integrity for anything (GUARANTEES #5 and #6), whatever the library does inside.
 * Automatic refresh is off as well: with a provider, a token is fetched only when Firestore, Auth or a Function call
 * needs one. Firestore sends the token itself; [CloudFunctions.callJson] adds it to every Function call. Nothing is
 * refused for a missing token until the founder turns enforcement on. The debug provider is installed only by
 * `src/debug`'s emulator launch (`ProofLaunch.emulators`, `--emulators`, through [attach] with its factory, so a later
 * attach cannot replace it), never in a release build: its library is a `debugImplementation`. iOS's twin:
 * AppCheck.swift (installed only through FirebaseGate, which runs only with an account).
 */
object AppCheckSetup {
    /** The header the callable protocol reads (firebase-functions' name). */
    const val HEADER = "X-Firebase-AppCheck"

    /** How long a Function call waits for a token before it goes without one (monitoring: never held up for long). */
    const val TOKEN_WAIT_MS = 3_000L

    private val installed = AtomicBoolean(false)

    /** Whether a provider was installed in this process (tests and the token read). */
    val isAttached: Boolean get() = installed.get()

    /** Installs the provider once per process (the first call wins): Play Integrity unless [factory] says otherwise,
     *  automatic refresh off. Call only when an account attaches (the JVM guard lists the call sites). */
    fun attach(factory: AppCheckProviderFactory = PlayIntegrityAppCheckProviderFactory.getInstance()) {
        if (!installed.compareAndSet(false, true)) return
        runCatching { FirebaseAppCheck.getInstance(FirebaseApp.getInstance()).installAppCheckProviderFactory(factory, false) }
            .onFailure { installed.set(false) }
    }

    /** The token for a Function call's header, or null (no provider attached, none in time, or attestation failed: an
     *  emulator, a phone without Play services). */
    suspend fun token(): String? = if (!isAttached) null else try {
        withTimeoutOrNull(TOKEN_WAIT_MS) { FirebaseAppCheck.getInstance().getAppCheckToken(false).awaitTask().token }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
