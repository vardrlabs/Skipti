package com.vardrlabs.skipti

import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import kotlinx.coroutines.withTimeoutOrNull

/**
 * D-273 (decisions 270, 405; ADR-0044): Firebase App Check, in monitoring mode. A signed-in phone proves to SKIPTI's
 * cloud that it runs the genuine app on a genuine device, through Google's Play Integrity. Installed by
 * [FirebaseConfig.configure], before anything can use the cloud, with automatic refresh OFF: a token is fetched only
 * when Firestore or a Function call needs one, so a phone with no account never contacts Play Integrity
 * (GUARANTEES #5 and #6). Firestore sends the token itself; [CloudFunctions.callJson] adds it to every Function call.
 * Nothing is refused for a missing token until the founder turns enforcement on. The debug provider is installed only
 * by `src/debug`'s emulator launch (`ProofLaunch.emulators`, `--emulators`), never in a release build: its library is a
 * `debugImplementation`. iOS's twin: AppCheck.swift.
 */
object AppCheckSetup {
    /** The header the callable protocol reads (firebase-functions' name). */
    const val HEADER = "X-Firebase-AppCheck"

    /** How long a Function call waits for a token before it goes without one (monitoring: never held up for long). */
    const val TOKEN_WAIT_MS = 3_000L

    /** Play Integrity, automatic refresh off. */
    fun install(app: FirebaseApp) {
        FirebaseAppCheck.getInstance(app).installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance(), false)
    }

    /** The token for a Function call's header, or null (none in time, or attestation failed: an emulator, a phone
     *  without Play services). */
    suspend fun token(): String? = try {
        withTimeoutOrNull(TOKEN_WAIT_MS) { FirebaseAppCheck.getInstance().getAppCheckToken(false).awaitTask().token }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
