// D-254 (decisions 228, 229): the approval gate's decisions, worked out
// without touching Firebase, so firebase/tests/approvals.test.mjs runs each
// one directly. index.js reads and writes approvals/{uid} and asks these.
//
// Anyone can sign in; until the founder approves the account, the cloud does
// nothing for it. The rules refuse every client write of an unapproved
// account; index.js refuses every callable but the ones that let a person
// leave (and the two that ask for and grant approval).

export const STATES = ['pending', 'approved', 'denied'];

/** The callables an unapproved account may still call: leaving never waits
 *  (sign out, delete, keep), asking for approval, and the admin's own call
 *  (which checks its own caller). Every other onCall starts with
 *  approvedCaller; approvals.test.mjs reads index.js and proves it. */
export const EXEMPT = ['signOutDevice', 'signOutEverywhere', 'requestDeletion', 'cancelDeletion', 'requestApproval', 'adminApprovals'];

/** What the gate reads of an approvals document (its data, or null when
 *  there is none): one of STATES, or 'none' (no document, or one holding
 *  only a deletion marker: the account never asked). */
export function stateOf(data) {
  return data && STATES.includes(data.state) ? data.state : 'none';
}

/** The refusal an unapproved caller gets, or null when approved. The words
 *  are shown to people (both phones map `details.approval` to their own). */
export function refusal(state) {
  if (state === 'approved') return null;
  return {
    message: state === 'denied' ? 'This account was not approved.' : 'This account is waiting for approval.',
    details: { approval: state },
  };
}

/** D-264 (decision 342): the longest push address requestApproval keeps:
 *  the same bound the rules put on a phone's `fcmToken` in
 *  users/{uid}/devices (shortText(fcmToken, 4096): a string of 1 to 4096
 *  UTF-16 code units, as JavaScript's length counts them). */
export const PUSH_TOKEN_MAX = 4096;

/** requestApproval's input, checked: `platform` 'ios' or 'android'; `name`
 *  the name the phone shows others, trimmed, 1 to 60 characters, or absent
 *  (null, undefined or blank). `token` is the caller's decoded ID token:
 *  the provider is its sign_in_provider; the email is kept only when the
 *  provider said it is verified. D-264 (decision 340): `testLab` absent,
 *  false or true (true: the Android app found Google's Test Lab setting, a
 *  Play pre-launch robot; a self-report, so an account that sets it falsely
 *  only hides itself from the alert and is still listed); (decision 342)
 *  `pushToken` absent, null or a push address of 1 to PUSH_TOKEN_MAX
 *  characters. Returns { error } or the fields. */
export function requestFields(data, token) {
  const platform = data?.platform;
  if (platform !== 'ios' && platform !== 'android') return { error: 'platform is not valid' };
  const testLab = data?.testLab;
  if (testLab !== undefined && testLab !== false && testLab !== true) return { error: 'testLab is not valid' };
  const pushToken = data?.pushToken ?? null;
  if (pushToken !== null && (typeof pushToken !== 'string' || pushToken.length < 1 || pushToken.length > PUSH_TOKEN_MAX)) {
    return { error: 'pushToken is not valid' };
  }
  const raw = data?.name;
  let name = null;
  if (raw != null) {
    if (typeof raw !== 'string') return { error: 'name is not valid' };
    const trimmed = raw.trim();
    if (trimmed.length > 60) return { error: 'name is not valid' };
    name = trimmed || null;
  }
  const provider = typeof token?.firebase?.sign_in_provider === 'string' ? token.firebase.sign_in_provider : null;
  const email = token?.email_verified === true && typeof token?.email === 'string' && token.email ? token.email : null;
  return { name, platform, provider, email, robot: testLab === true, pushToken };
}

/** What requestApproval writes over the stored document (`data`, or null):
 *  no decision yet and none asked ('none'): a new pending request; pending:
 *  the name, platform, email and robot flag refreshed (never requestedAt);
 *  decided: nothing (null). `now` is the server-time sentinel; `drop` the
 *  field-delete sentinel, for a name, email or robot flag no longer given.
 *  D-264: `robot: true` only when the phone said so; never false. The push
 *  address is never written here (tokenWrite: approvalTokens/{uid}). */
export function requestWrite(data, fields, now, drop) {
  const state = stateOf(data);
  if (state === 'approved' || state === 'denied') return null;
  const optional = { name: fields.name ?? drop, email: fields.email ?? drop, robot: fields.robot === true ? true : drop };
  if (state === 'pending') return { platform: fields.platform, ...optional };
  const fresh = { state: 'pending', requestedAt: now, platform: fields.platform };
  if (fields.provider) fresh.provider = fields.provider;
  if (fields.name) fresh.name = fields.name;
  if (fields.email) fresh.email = fields.email;
  if (fields.robot === true) fresh.robot = true;
  return fresh;
}

/** D-264 (decision 342): what requestApproval writes to approvalTokens/{uid}
 *  (replacing any older one), or null: only when the phone gave a push
 *  address and the call wrote a request (`write`, requestWrite's answer: a
 *  new or refreshed pending one; a decided account's call writes nothing).
 *  No client reads or writes that collection; adminApprovals' decide sends
 *  the one "You're approved" push to it and deletes it. */
export function tokenWrite(write, fields, now) {
  if (!write || typeof fields?.pushToken !== 'string' || !fields.pushToken) return null;
  return { token: fields.pushToken, platform: fields.platform, at: now };
}

/** D-264 (decision 339): the one structured log line a NEW request makes
 *  (the stored state was 'none'), which the founder's Cloud Monitoring alert
 *  matches on jsonPayload.event and jsonPayload.robot; null for a refresh or
 *  a decided account. Nothing else: no uid, name, email or token. */
export const WAITING_MESSAGE = 'approval: waiting';
export function waitingLine(data, fields) {
  if (stateOf(data) !== 'none') return null;
  return { event: 'approval_waiting', robot: fields?.robot === true };
}

/** D-264 (decision 342): the one push an approval sends, without its token.
 *  The platform blocks are the group push's (push.message): iOS plays the
 *  default sound, Android posts on the one channel the app makes
 *  ("group-activity"). `kind: 'approved'` carries no group or expense: a tap
 *  opens the app. */
export const APPROVED_TITLE = 'You\'re approved';
export const APPROVED_BODY = 'Your account is ready. Open SKIPTI to start sharing groups.';
export function approvedPush() {
  return {
    notification: { title: APPROVED_TITLE, body: APPROVED_BODY },
    data: { kind: 'approved' },
    apns: { payload: { aps: { sound: 'default' } } },
    android: { priority: 'high', notification: { channelId: 'group-activity' } },
  };
}

/** D-264 (decision 340): whether "Deny all robots" denies this approvals
 *  document: pending AND flagged robot (exactly true). Read again inside the
 *  transaction that denies it, so an approval or a refresh since the query
 *  wins. */
export function deniesAsRobot(data) {
  return stateOf(data) === 'pending' && data.robot === true;
}

/** Whether the caller is the admin: its uid is the configured one (never an
 *  empty value: an unset param refuses everyone) AND it signed in with
 *  Google (an Apple account given the same uid is not the admin). */
export function isAdmin(uid, provider, adminUid) {
  const admin = typeof adminUid === 'string' ? adminUid.trim() : '';
  return admin !== '' && typeof uid === 'string' && uid === admin && provider === 'google.com';
}

/** The origins adminApprovals answers (its CORS list): the admin site's two
 *  hosts, and the page served locally against the emulators (localhost or
 *  127.0.0.1, any port). Exact strings and anchored patterns, so no other
 *  site's page can read an answer, even one that holds the admin's token. */
export const ADMIN_ORIGINS = [
  'https://skipti-26-admin.web.app', 'https://skipti-26-admin.firebaseapp.com',
  /^http:\/\/localhost(:\d+)?$/, /^http:\/\/127\.0\.0\.1(:\d+)?$/,
];

/** adminApprovals' refusal of anyone else: the caller's own id, so the
 *  founder can copy his into the param on deploy day. */
export const NOT_ADMIN = 'This is not the admin account.';

const millis = (t) => (typeof t?.toMillis === 'function' ? t.toMillis() : null);

/** One row of the admin list: the stored fields plus `uid`, times as millis.
 *  Optional fields are left out when absent. */
export function row(uid, data) {
  const out = { uid, state: data.state, requestedAt: millis(data.requestedAt) ?? 0 };
  for (const k of ['name', 'platform', 'provider', 'email', 'decidedBy']) {
    if (typeof data[k] === 'string' && data[k]) out[k] = data[k];
  }
  if (data.robot === true) out.robot = true; // D-264: flagged on the admin page
  const decided = millis(data.decidedAt);
  if (decided !== null) out.decidedAt = decided;
  return out;
}

/** The name a profile (users/{uid}, its data or null) shows others, trimmed,
 *  1 to 60 characters, or null. D-254 look fix 4: an approved account's row
 *  lacking a name takes it (a migrated account never asked, and a denial
 *  dropped a re-approved one's), and the migration copies it into the
 *  approval it writes. A denied row never takes it (fix wave M5). */
export function profileName(profile) {
  const raw = profile?.name;
  if (typeof raw !== 'string') return null;
  const name = raw.trim();
  return name && name.length <= 60 ? name : null;
}

/** The list's rows, newest request first, at most `max`. */
export function newestFirst(rows, max = 500) {
  return [...rows].sort((a, b) => b.requestedAt - a.requestedAt || (a.uid < b.uid ? -1 : 1)).slice(0, max);
}

/** Whether the migration (fix wave M1: it runs again whenever asked)
 *  approves a profile whose approvals document is `data` (or null): no
 *  document or no decision yet (its profile
 *  predates the gate: the rules refuse a profile to an unapproved account);
 *  a denied or approved one is left alone. */
export function migrates(data) {
  const state = stateOf(data);
  return state === 'none' || state === 'pending';
}

/** The admin's decision, checked: { uid, state } or { error }. */
export function decision(data, uidPattern) {
  const uid = data?.uid;
  if (typeof uid !== 'string' || !uidPattern.test(uid)) return { error: 'uid is not valid' };
  if (data?.state !== 'approved' && data?.state !== 'denied') return { error: 'state is not valid' };
  return { uid, state: data.state };
}

/** Batches of at most 400 writes (Firestore allows 500; migrate keeps room). */
export const BATCH = 400;

/** The admin list reads at most this many documents a state: the newest
 *  requests, ordered in the query (fix wave M4: the composite index
 *  approvals (state ASC, requestedAt DESC) in firestore.indexes.json, which
 *  must be READY before the Functions deploy). */
export const LIST_MAX = 500;
