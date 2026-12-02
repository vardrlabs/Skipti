// D-270: the Functions Framework, run. Production serves every Function through
// `@google-cloud/functions-framework` (ours since D-261: Google's buildpack starts
// the copy in our lock), but the Functions emulator runs its own Node runtime, so
// no other test here ever loads the Framework. This one starts the locked binary
// the way Cloud Run does (FUNCTION_TARGET, FUNCTION_SIGNATURE_TYPE=http, PORT)
// on a real callable, against the Auth and Firestore emulators, and proves the
// layer in front of our code: it loads our ES module, routes the root path,
// parses JSON (and refuses a broken or trailing-garbage body before our code
// runs), and firebase-functions still checks the caller's sign-in.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { gzipSync } from 'node:zlib';
import { setTimeout as sleep } from 'node:timers/promises';

const PROJECT = 'demo-skipti';
const FS_HOST = process.env.FIRESTORE_EMULATOR_HOST ?? `127.0.0.1:${process.env.FIRESTORE_PORT ?? 8180}`;
const AUTH_HOST = process.env.FIREBASE_AUTH_EMULATOR_HOST ?? `127.0.0.1:${process.env.AUTH_PORT ?? 9099}`;
const DOCS = `projects/${PROJECT}/databases/(default)/documents`;
// Beside the Functions emulator's port, never on it (5301 by default, 15301 for a suite offset by 10000).
const PORT = Number(process.env.FUNCTIONS_PORT ?? 5001) + 300;
const URL_ROOT = `http://127.0.0.1:${PORT}`;
const source = fileURLToPath(new URL('../functions', import.meta.url));

let server;
let log = '';
let token;

async function waitUp() {
  for (let i = 0; i < 150; i++) {
    if (server.exitCode !== null) throw new Error(`the Framework exited (${server.exitCode}):\n${log}`);
    try { await fetch(`${URL_ROOT}/robots.txt`); return; } catch { await sleep(100); }
  }
  throw new Error(`the Framework never listened on ${PORT}:\n${log}`);
}

before(async () => {
  assert.equal((await fetch(`http://${FS_HOST}/emulator/v1/${DOCS}`, { method: 'DELETE' })).status, 200);
  await fetch(`http://${AUTH_HOST}/emulator/v1/projects/${PROJECT}/accounts`, { method: 'DELETE' });
  const signUp = await (await fetch(`http://${AUTH_HOST}/identitytoolkit.googleapis.com/v1/accounts:signUp?key=fake`, {
    method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ returnSecureToken: true }),
  })).json();
  assert.ok(signUp.idToken, 'an Auth emulator account');
  token = signUp.idToken;
  const approve = await fetch(`http://${FS_HOST}/v1/${DOCS}/approvals/${signUp.localId}`, {
    method: 'PATCH', headers: { 'content-type': 'application/json', authorization: 'Bearer owner' },
    body: JSON.stringify({ fields: { state: { stringValue: 'approved' } } }),
  });
  assert.equal(approve.status, 200, 'approved (D-254)');
  server = spawn(process.execPath, ['node_modules/.bin/functions-framework'], {
    cwd: source,
    env: {
      PATH: process.env.PATH, HOME: process.env.HOME, TMPDIR: process.env.TMPDIR,
      FUNCTION_TARGET: 'checkUsername', FUNCTION_SIGNATURE_TYPE: 'http', PORT: String(PORT),
      GCLOUD_PROJECT: PROJECT, FIREBASE_CONFIG: JSON.stringify({ projectId: PROJECT }),
      FIRESTORE_EMULATOR_HOST: FS_HOST, FIREBASE_AUTH_EMULATOR_HOST: AUTH_HOST,
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  server.stdout.on('data', (d) => { log += d; });
  server.stderr.on('data', (d) => { log += d; });
  await waitUp();
});

after(async () => {
  if (server && server.exitCode === null) {
    server.kill('SIGTERM');
    await new Promise((resolve) => server.once('exit', resolve));
  }
});

const call = (body, headers = {}, path = '/') => fetch(`${URL_ROOT}${path}`, {
  method: 'POST', headers: { 'content-type': 'application/json', ...headers }, body,
});
const signedIn = () => ({ authorization: `Bearer ${token}` });
// firebase-functions logs this line when a callable has checked its caller, before our code runs. The refusal tests
// count it to prove the callable never ran; the signed-in test proves the line still exists, so a rewording upstream
// turns the suite red instead of letting those counts pass for nothing.
const VERIFIED = /Callable request verification/g;
const verified = () => (log.match(VERIFIED) ?? []).length;
async function verifiedAfterSettling(minimum = 0) {
  // stdout reaches us asynchronously: give a log line written before the response time to arrive.
  for (let i = 0; i < 20 && verified() < minimum; i++) await sleep(50);
  await sleep(150);
  return verified();
}
async function refusedByTheParser(r, before) {
  assert.equal(r.status, 400);
  // The parser's own refusal (Express's error page), not firebase-functions' JSON envelope for a bad request.
  assert.match(r.headers.get('content-type') ?? '', /^text\/html/, 'refused by the parser, not by the callable');
  assert.doesNotMatch(await r.text(), /INVALID_ARGUMENT/);
  assert.equal(await verifiedAfterSettling(), before, 'the callable never ran');
}
const data = (username) => JSON.stringify({ data: { username } });

test('D-270: the running Framework is the one package.json pins, on Express 5', () => {
  const pkg = JSON.parse(readFileSync(new URL('../functions/package.json', import.meta.url), 'utf8'));
  const installed = JSON.parse(readFileSync(new URL('../functions/node_modules/@google-cloud/functions-framework/package.json', import.meta.url), 'utf8'));
  assert.equal(installed.version, pkg.dependencies['@google-cloud/functions-framework']);
  // The Express the framework itself loads, resolved from the framework's own folder as Node does.
  const fromFramework = createRequire(new URL('../functions/node_modules/@google-cloud/functions-framework/package.json', import.meta.url));
  const express = JSON.parse(readFileSync(fromFramework.resolve('express/package.json'), 'utf8'));
  assert.equal(express.version.split('.')[0], '5');
  assert.match(log, /Function: checkUsername/);
  assert.match(log, /Signature type: http/);
});

test('D-270: a signed-in, approved call through the Framework reaches our code on the root path', async () => {
  const before = verified();
  const r = await call(data('quietfalcon7'), signedIn());
  assert.equal(r.status, 200);
  assert.deepEqual(await r.json(), { result: { available: true } });
  assert.equal(r.headers.get('x-powered-by'), null, 'the Framework still hides Express');
  assert.ok(await verifiedAfterSettling(before + 1) >= before + 1,
    'firebase-functions still logs "Callable request verification" (the refusal tests count it)');
});

test('D-270: a call with no sign-in is refused by firebase-functions behind the Framework', async () => {
  const r = await call(data('quietfalcon7'));
  assert.equal(r.status, 401);
  assert.deepEqual(await r.json(), { error: { message: 'Sign in first.', status: 'UNAUTHENTICATED' } });
});

test('D-270: a broken JSON body is refused by the Framework\'s parser before our code runs', async () => {
  const before = await verifiedAfterSettling();
  await refusedByTheParser(await call('{"data":', signedIn()), before);
});

test('D-270: a gzip body with bytes after it (GHSA-27r3-jxmh-p828\'s shape) is refused, a clean one is read', async () => {
  const clean = await call(gzipSync(data('quietfalcon7')), { ...signedIn(), 'content-encoding': 'gzip' });
  assert.equal(clean.status, 200);
  assert.deepEqual(await clean.json(), { result: { available: true } });
  const trailing = Buffer.concat([gzipSync(data('quietfalcon7')), Buffer.from('trailing-garbage')]);
  const before = await verifiedAfterSettling();
  await refusedByTheParser(await call(trailing, { ...signedIn(), 'content-encoding': 'gzip' }), before);
});
