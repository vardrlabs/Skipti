# ADR-0044: Apple's and Google's app attestation services join guarantee 6 (App Check), and a group's records are capped per day

Status: Accepted (the founder, 2026-12-02: decisions 405 and 406, settling decision 402; App Check approved as a
dependency in decision 270; D-273. Amends GUARANTEES #6. Amended the same day by decision 413, D-273's fix wave:
GUARANTEES #2 now states the per-group limit itself; see "Guarantee 2" below.)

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
   them." The last sentence still holds, per platform. On iOS, App Check's provider factory is set inside
   `FirebaseConfig.configure`, which only `FirebaseGate` calls, and the gate configures only with an account (or to
   settle an owed notification-address delete after signing out). On Android, Firebase itself is configured at every
   launch, so the provider is NOT installed there: `AppCheckSetup.attach` installs it only when an account attaches
   (the sign-in once the vault keeps the account, a return to the front with an account signed in, or a Function
   call, which needs one), and a JVM guard lists those call sites (review I2; a no-account launch on an emulator with
   its traffic captured shows no App Check or Play Integrity request). On both, automatic refresh is off, so even with
   a provider a token is fetched only when Firestore, Auth or a Function call needs one: at the earliest, the sign-in
   tap's own Auth request.
2. **App Check ships in monitoring mode.** iOS installs App Attest, falling back to DeviceCheck only where
   `DCAppAttestService` says App Attest is unsupported; Android installs Play Integrity. A debug provider exists only
   in Debug builds run against the local emulators (`--emulators`), never in a release. The phones send their token
   with every Firestore request (the SDKs do it) and with every Cloud Function call (the `X-Firebase-AppCheck`
   header). Nothing is refused for a missing or bad token: each callable logs the verdict (valid, invalid or missing)
   and the console shows Firestore's metrics. The founder turns enforcement on in the console later (Firestore), and a
   later unit turns `enforceAppCheck` on for the callables, once the metrics show the real apps pass.
3. **A group's records are capped at 2,000 a day** (`recordCap()` in `firebase/firestore.rules`, `RecordCap.cap` on
   iOS and `RecordCap.CAP` on Android, one number read by the tests of all three). "A day" is a window of at least a
   day that opens at the first write after the last window ended, so up to about 4,000 records can land within hours
   that straddle a window's end; never more than 2,000 inside one window. Each record a phone writes in a group is counted on the
   group's counter (`groups/{g}/quota/records`: `n`, `start`, `records`) in the same transaction; the rules make the
   counter climb by exactly the records it lists, never past the cap within a window, and open a new window only a
   day after the last one began. A refused write stays pending on the phone, never parked, and the group's page says
   the group reached its daily limit.
4. **The cap has a version gate** (`recordCapEnforced()` in the rules). While it is false the rules still take a
   group record with no counter, which is what a 0.5.1 phone writes, and a counter written with records must still be
   right. The founder turns it to true, one deploy of the rules, once every tester runs 0.5.2. From then on a 0.5.1
   phone's group records are refused: they stay on that phone (its group page says "One change could not sync. It is
   still on this phone."), and when it is updated, a one-time step (`sync/migrations/unpark-groups-d273`) sends them
   with the counter. The record header and ingest are untouched, so no cursor moves.

## Guarantee 2

At first this ADR read GUARANTEES #2 ("No cap, meter, cooldown or interstitial on logging an expense") as untouched,
because logging writes to the phone's own ledger, which the cap never touches. The founder chose instead to state the
limit in the guarantee itself (decision 413, the same day), so nobody has to read it in. #2 now says: "No cap, meter,
cooldown or interstitial on logging an expense. One limit applies to sharing: a group's copy in SKIPTI's cloud takes up
to 2,000 changes a day, and anything past that stays on your phone and goes up the next day." What a person sees at
the limit: the expense is saved, shown and counted on their phone at once, with or without a network; the group's
page on that phone says "This group reached its daily limit for changes. Yours are still on this phone and go up
later."; the other members see those changes when the window ends, up to about a day after it began. Nothing is
refused on the phone, nothing is lost, and no screen stands between a person and logging. GUARANTEES.md, SPEC 1.3,
README and CLAUDE.md quote the new words.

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

- The debug provider in `--emulators` runs exchanges its debug secret with PRODUCTION App Check (the Firestore emulator
  ignores App Check, so it buys nothing in a look) and prints that secret to the console or logcat. Never register a
  token printed by a look.
- From the merge on, every signed iOS device build needs the App Attest capability on the App ID (the entitlement is
  in `Skipti.entitlements`): automatic signing may add it, a manual profile fails to sign.

## Overturn

- #6: remove App Check (both SDKs and the header) and restore #6's earlier text with a dated amendment.
- The cap: change `recordCap()`, `RecordCap.cap` and `RecordCap.CAP` together (the tests pin them equal), or set
  `recordCapEnforced()` back to false to stop refusing uncounted records; the counter stays harmless.
- Never roll the rules back to 0.5.1's once a 0.5.2 phone exists: their counter read is refused, and every 0.5.2
  phone parks its group records (three daily retries; the one-time unpark has already run). Roll back by setting the
  gate to false instead.
