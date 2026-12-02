# ADR-0044: Apple's and Google's app attestation services join guarantee 6 (App Check), and a group's records are capped per day

Status: Accepted (the founder, 2026-12-02: decisions 405 and 406, settling decision 402; App Check approved as a
dependency in decision 270; D-273. Amends GUARANTEES #6. #2 holds as worded: see "Guarantee 2" below.)

## Context

Anyone with a signed-in Firebase account can talk to SKIPTI's cloud with any client, not only SKIPTI's builds
(CLOUD-SECURITY G-05). Firebase App Check narrows that: each phone proves, through its platform's attestation service,
that the request comes from the genuine SKIPTI app on a genuine device, and the cloud can be told to refuse requests
without that proof. On an iPhone the proof comes from Apple's App Attest (DeviceCheck where App Attest is unavailable);
on Android from Google's Play Integrity. Both are network services of Apple and Google.

GUARANTEES #6 named only SKIPTI's cloud, the sign-in provider the person taps, and Apple's or Google's push service.
A phone that contacts App Attest or Play Integrity would break it as worded, and ADR-0013 makes a guarantee change a
fork, never a quiet edit. Decision 270 approved the dependency but not the guarantee, so decision 402 held both for the
founder; on 2026-12-02 he chose to amend #6 (decision 405).

Records a phone writes to a group were unlimited (decision 317 accepted that for 0.5.1): a member, or a client that is
not SKIPTI, could fill a group's log as fast as Firestore takes writes, and every member's phone and every Function
that reads the log pays for it. Decision 317 sent the cap to 0.5.2 with App Check; decision 406 chose to ship it with a
version gate, because 0.5.1 phones write records without anything the rules could count.

## Decision

1. **GUARANTEES #6 is amended** to name Apple's and Google's app attestation services beside the push services. The
   new text: "The app talks to SKIPTI's cloud, which runs on Google Firebase; to Apple or Google when you tap Sign in
   with them, through your phone's own sign-in screen; to Apple's or Google's push service, which delivers
   notifications; and to Apple's or Google's app attestation service (App Attest or DeviceCheck on an iPhone, Play
   Integrity on Android), which tells SKIPTI's cloud that a request comes from the real app on a real phone. No CDN,
   no web fonts, no crash reporter, no analytics, no attribution SDK. Without an account, the app contacts none of
   them." The last sentence still holds: App Check is set up only inside `FirebaseGate` / `FirebaseConfig`, which run
   only with an account (or to settle an owed notification-address delete after signing out), and a token is fetched
   only when the cloud is used (automatic refresh is off), so a phone with no account never contacts either service.
2. **App Check ships in monitoring mode.** iOS installs App Attest, falling back to DeviceCheck only where
   `DCAppAttestService` says App Attest is unsupported; Android installs Play Integrity. A debug provider exists only
   in Debug builds run against the local emulators (`--emulators`), never in a release. The phones send their token
   with every Firestore request (the SDKs do it) and with every Cloud Function call (the `X-Firebase-AppCheck`
   header). Nothing is refused for a missing or bad token: each callable logs the verdict (valid, invalid or missing)
   and the console shows Firestore's metrics. The founder turns enforcement on in the console later (Firestore), and a
   later unit turns `enforceAppCheck` on for the callables, once the metrics show the real apps pass.
3. **A group's records are capped at 2,000 a day** (`recordCap()` in `firebase/firestore.rules`, `RecordCap.cap` on
   both shells, one number read by the tests of all three). Each record a phone writes in a group is counted on the
   group's counter (`groups/{g}/quota/records`: `n`, `start`, `records`) in the same transaction; the rules make the
   counter climb by exactly the records it lists, never past the cap within a window, and open a new window only a
   day after the last one began. A refused write stays pending on the phone, never parked, and the group's page says
   the group reached today's limit.
4. **The cap has a version gate** (`recordCapEnforced()` in the rules). While it is false the rules still take a
   group record with no counter, which is what a 0.5.1 phone writes, and a counter written with records must still be
   right. The founder turns it to true, one deploy of the rules, once every tester runs 0.5.2. From then on a 0.5.1
   phone's group records are refused: they stay on that phone (its group page says "One change could not sync. It is
   still on this phone."), and when it is updated, a one-time step (`sync/migrations/unpark-groups-d273`) sends them
   with the counter. The record header and ingest are untouched, so no cursor moves.

## Guarantee 2

GUARANTEES #2 says there is no cap, meter, cooldown or interstitial on logging an expense. Logging an expense writes it
to the phone's own ledger, which the cap never touches: the expense is saved, shown and counted in every balance on
that phone at once, with or without a network. The cap limits how fast a group's cloud log takes records from phones,
2,000 a day, about forty times a busy group's day; only a very large import into a new group reaches it, and its rest
goes up over the following days. Nothing is refused on the phone, nothing is lost, and no screen stands between a
person and logging. If the founder reads #2 as covering a group's cloud copy too, the overturn below applies.

## Consequences

- Each signed-in phone contacts Apple's or Google's attestation service from time to time (when its App Check token
  expires and the cloud is used). The service learns that this device runs SKIPTI; it receives none of the ledger. The
  privacy page (Version 5, amended before its deploy) and THREAT_MODEL.md say so.
- New code: `FirebaseAppCheck` from the already-pinned Firebase SPM package (12.19.3; its `app-check` dependency was
  already in Package.resolved) on iOS, `firebase-appcheck-playintegrity` (and `firebase-appcheck-debug` in Debug only)
  from the pinned Firebase BoM on Android, each justified under CONTRIBUTING rule 4.
- The rules gain one counter document per group, one more document read per group record write, and one transaction
  (one read, up to 100 writes) per chunk of a group's records instead of a plain batch.
- Deploy order on the day: Functions, then the rules with the gate off, then Hosting, all before any 0.5.2 phone
  reaches a tester (a 0.5.2 phone writes the counter, which the 0.5.1 rules refuse); the gate turns on later, after
  every tester has updated. The App Check registration of both apps is the founder's console step.

## Overturn

- #6: remove App Check (both SDKs and the header) and restore #6's earlier text with a dated amendment.
- The cap: change `recordCap()` and `RecordCap.cap` together (the tests pin them equal), or set `recordCapEnforced()`
  back to false to stop refusing uncounted records; the counter stays harmless.
