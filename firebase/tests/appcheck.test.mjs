// D-273 (decisions 270, 405): App Check in monitoring mode. The callables log the verdict (appcheck.js) and refuse
// nothing for a missing or invalid App Check token; the source is pinned so enforcement cannot be turned on by a
// quiet edit. Run by scripts/firebase-rules-test.sh against the emulators (project demo-skipti).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import * as appCheck from '../functions/appcheck.js';

const PROJECT = 'demo-skipti';
const FS = `http://127.0.0.1:${process.env.FIRESTORE_PORT ?? 8180}`;
const FN = `http://127.0.0.1:${process.env.FUNCTIONS_PORT ?? 5001}/${PROJECT}/us-central1`;
const DOCS = `projects/${PROJECT}/databases/(default)/documents`;
const SOURCE = readFileSync(new URL('../functions/index.js', import.meta.url), 'utf8');

const b64 = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
function idToken(uid) {
  const now = Math.floor(Date.now() / 1000);
  return `${b64({ alg: 'none', typ: 'JWT' })}.${b64({
    iss: `https://securetoken.google.com/${PROJECT}`, aud: PROJECT, iat: now, exp: now + 3600,
    auth_time: now, sub: uid, user_id: uid, firebase: { sign_in_provider: 'google.com', identities: {} },
  })}.`;
}
const header = (value) => ({ header: (name) => (name === appCheck.HEADER ? value : undefined) });

test('the verdict: valid only when the framework verified the token; a bad one and none are told apart', () => {
  assert.equal(appCheck.verdict({ app: { appId: '1:2:ios:3' }, rawRequest: header('t') }), 'valid');
  assert.equal(appCheck.verdict({ rawRequest: header('not-a-token') }), 'invalid');
  assert.equal(appCheck.verdict({ rawRequest: header(undefined) }), 'missing');
  assert.equal(appCheck.verdict({ rawRequest: header('') }), 'missing');
  assert.equal(appCheck.verdict({}), 'missing');
  assert.equal(appCheck.verdict(undefined), 'missing');
});

test('the log line carries the verdict and the attested app id, never the token, the uid or the data', () => {
  const request = {
    app: { appId: '1:2:android:3', token: { sub: 'secret' } }, auth: { uid: 'alice' }, data: { x: 1 },
    rawRequest: header('eyJ.secret.token'),
  };
  assert.deepEqual(appCheck.logFields(request), { verdict: 'valid', app: '1:2:android:3' });
  assert.deepEqual(appCheck.logFields({ rawRequest: header('eyJ.secret.token'), auth: { uid: 'alice' } }), { verdict: 'invalid' });
  assert.ok(!JSON.stringify(appCheck.logFields(request)).includes('secret'));
});

test('monitoring only: no callable enforces App Check or consumes a token, and every one shares CALLABLE', () => {
  assert.equal(appCheck.ENFORCE, false);
  assert.match(SOURCE, /const CALLABLE = \{ invoker: 'public', enforceAppCheck: appCheck\.ENFORCE \};/);
  assert.doesNotMatch(SOURCE, /enforceAppCheck:\s*true/);
  assert.doesNotMatch(SOURCE, /consumeAppCheckToken/);
  const calls = SOURCE.match(/onCall\([^,]*,/g) ?? [];
  assert.ok(calls.length >= 20, `found ${calls.length} callables`);
  for (const c of calls) assert.match(c, /^onCall\((CALLABLE|\{ \.\.\.CALLABLE[^,]*),$/, c);
});

test('every callable logs the verdict first: its first statement is signedIn or approvedCaller, and signedIn logs first', () => {
  assert.match(SOURCE, /function signedIn\(request\) \{\n  logger\.info\('app check', appCheck\.logFields\(request\)\);\n/);
  assert.match(SOURCE, /async function approvedCaller\(request\) \{\n  const uid = signedIn\(request\);/);
  const bodies = [...SOURCE.matchAll(/= onCall\([^\n]*async \(request\) => \{\n([^\n]*)\n/g)];
  assert.ok(bodies.length >= 20);
  for (const [, first] of bodies) {
    assert.match(first, /^  (const uid = )?(await approvedCaller|signedIn)\(request\);$/, first);
  }
});

async function approve(uid) {
  const r = await fetch(`${FS}/v1/${DOCS}/approvals/${uid}`, {
    method: 'PATCH', headers: { 'content-type': 'application/json', authorization: 'Bearer owner' },
    body: JSON.stringify({ fields: { state: { stringValue: 'approved' } } }),
  });
  assert.equal(r.status, 200);
}
async function call(name, uid, data, extra = {}) {
  const r = await fetch(`${FN}/${name}`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', authorization: `Bearer ${idToken(uid)}`, ...extra },
    body: JSON.stringify({ data }),
  });
  return { status: r.status, body: await r.json() };
}

test('a call with no App Check token, or one that does not verify, is still answered (monitoring, not enforcing)', async () => {
  await approve('appcheck-alice');
  const none = await call('checkUsername', 'appcheck-alice', { username: 'alice_ac' });
  assert.equal(none.status, 200, JSON.stringify(none.body));
  assert.equal(none.body.result?.available, true);
  const bad = await call('checkUsername', 'appcheck-alice', { username: 'alice_ac' }, { [appCheck.HEADER]: 'not-a-token' });
  assert.equal(bad.status, 200, JSON.stringify(bad.body));
  assert.equal(bad.body.result?.available, true);
});
