// D-273 (decisions 270, 405): App Check in MONITORING mode. The phones attest themselves (App Attest, with
// DeviceCheck where App Attest is unavailable, on iOS; Play Integrity on Android) and send the App Check token with
// every Firestore request and every call here; nothing is refused for a missing or bad token until the founder turns
// enforcement on in the console (Firestore) and here (`enforceAppCheck`, a later unit). Until then each callable
// logs what it saw, so the console's metrics and these logs show how many real calls would pass before anything is
// enforced. The framework already verified the token before the handler runs (firebase-functions sets
// `request.app` only for a valid one, and lets an invalid one through with a warning while enforcement is off).

/** The App Check header the callable protocol carries (firebase-functions reads the same one). */
export const HEADER = 'X-Firebase-AppCheck';

/** Callables never enforce App Check yet: monitoring only (decision 405). The source test pins it. */
export const ENFORCE = false;

/** What a callable saw: 'valid' (the framework verified the token), 'invalid' (a token that did not verify, let
 *  through while enforcement is off) or 'missing' (no token: an older app, a simulator, a phone whose attestation
 *  failed, or a client that is not SKIPTI). Never the token itself. */
export function verdict(request) {
  if (request?.app) return 'valid';
  const header = typeof request?.rawRequest?.header === 'function' ? request.rawRequest.header(HEADER) : undefined;
  return header ? 'invalid' : 'missing';
}

/** The log line's fields: the verdict and, for a valid token, the attested app's public Firebase app id (which of
 *  the two apps called). No uid, no token, no request data. */
export function logFields(request) {
  const v = verdict(request);
  return v === 'valid' && typeof request.app.appId === 'string' ? { verdict: v, app: request.app.appId } : { verdict: v };
}
