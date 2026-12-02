// D-273 (decisions 270, 317, 405, 406): the per-group record cap and its version gate, against the Firestore
// emulator. Every record a phone writes in a group is counted on groups/{g}/quota/records in the same request; the
// counter climbs by exactly the records it lists, never past recordCap() in one window, and a new window opens only
// a day after the last one began. The gate (recordCapEnforced) is false in the file as committed (0.5.1 phones write
// no counter); the second half of this file loads the same rules with the gate turned on, as the founder's later
// deploy will, and restores the file's rules afterwards. Run by scripts/firebase-rules-test.sh.
import { test, beforeEach, after } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const PROJECT = 'demo-skipti';
const FS = `http://127.0.0.1:${process.env.FIRESTORE_PORT ?? 8180}`;
const DOCS = `projects/${PROJECT}/databases/(default)/documents`;
const RULES_FILE = new URL('../firestore.rules', import.meta.url);
const RULES = readFileSync(RULES_FILE, 'utf8');
const GATE_OFF = 'function recordCapEnforced() {\n      return false;\n    }';
const GATE_ON = 'function recordCapEnforced() {\n      return true;\n    }';
const CAP = Number(/function recordCap\(\) \{\s*return (\d+);/.exec(RULES)[1]);

const b64 = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
function token(uid) {
  const now = Math.floor(Date.now() / 1000);
  return `${b64({ alg: 'none', typ: 'JWT' })}.${b64({
    iss: `https://securetoken.google.com/${PROJECT}`, aud: PROJECT, iat: now, exp: now + 3600,
    auth_time: now, sub: uid, user_id: uid,
    firebase: { sign_in_provider: 'google.com', identities: {} },
  })}.`;
}
const auth = (uid) => (uid === 'owner' ? 'Bearer owner' : `Bearer ${token(uid)}`);

const SERVER_TIME = Symbol('serverTime');
function value(v) {
  if (v === null) return { nullValue: null };
  if (typeof v === 'string') return { stringValue: v };
  if (typeof v === 'boolean') return { booleanValue: v };
  if (typeof v === 'number') return { integerValue: String(v) };
  if (v instanceof Date) return { timestampValue: v.toISOString() };
  if (v instanceof Uint8Array) return { bytesValue: Buffer.from(v).toString('base64') };
  if (Array.isArray(v)) return { arrayValue: { values: v.map(value) } };
  if (v && typeof v.timestampValue === 'string') return v; // a timestamp read back, to the microsecond
  return { mapValue: { fields: fields(v) } };
}
function fields(o) {
  return Object.fromEntries(Object.entries(o).filter(([, v]) => v !== SERVER_TIME).map(([k, v]) => [k, value(v)]));
}

/** One write of a commit: `create` (must not exist) or `set` (no precondition, what the apps' transactions send). */
function w(path, data, mode = 'set') {
  const out = { update: { name: `${DOCS}/${path}`, fields: fields(data) } };
  const stamps = Object.entries(data).filter(([, v]) => v === SERVER_TIME).map(([k]) => k);
  if (stamps.length) out.updateTransforms = stamps.map((f) => ({ fieldPath: f, setToServerValue: 'REQUEST_TIME' }));
  if (mode === 'create') out.currentDocument = { exists: false };
  return out;
}
async function commit(uid, writes) {
  const r = await fetch(`${FS}/v1/projects/${PROJECT}/databases/(default)/documents:commit`, {
    method: 'POST', headers: { 'content-type': 'application/json', authorization: auth(uid) },
    body: JSON.stringify({ writes }),
  });
  await r.text();
  return r.status;
}
async function read(uid, path) {
  const r = await fetch(`${FS}/v1/${DOCS}/${path}`, { headers: { authorization: auth(uid) } });
  return { status: r.status, doc: r.status === 200 ? await r.json() : null };
}
async function loadRules(content) {
  const r = await fetch(`${FS}/emulator/v1/projects/${PROJECT}:securityRules`, {
    method: 'PUT', headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ rules: { files: [{ name: 'firestore.rules', content }] } }),
  });
  assert.equal(r.status, 200, `rules load: ${await r.text()}`);
}

const OK = 200;
const DENIED = 403;
const G = 'f'.repeat(32); // the group
const D = 'b'.repeat(32); // a device
const QUOTA = `groups/${G}/quota/records`;
let next = 0;
/** A fresh record id, as both shells' CloudRecords.documentId writes it (millis-counter-device). */
const rid = () => `1790000000123-${next++}-${D}`;
const record = (author, id) => {
  const [millis, counter] = id.split('-');
  return {
    type: '1', hlc: { millis: Number(millis), counter: Number(counter), device: D }, authorUid: author, deviceId: D,
    createdAt: SERVER_TIME,
    payload: { version: 1, epoch: 0, flags: 0, nonce: new Uint8Array([1, 2, 3, 4]),
      blob: new Uint8Array(Buffer.from('{"amountMinor":120000,"currency":"USD"}')) },
  };
};
const recW = (author, id) => w(`groups/${G}/records/${id}`, record(author, id));
/** The counter as a phone writes it: a new window (server time) or the window it read (its start, unchanged). */
const counter = (n, records, start = SERVER_TIME) => w(QUOTA, { n, start, records });
async function quota() {
  const { doc } = await read('owner', QUOTA);
  return doc && { n: Number(doc.fields.n.integerValue), start: doc.fields.start, records: doc.fields.records };
}
/** Seeds the counter as the owner (the Admin SDK's view; rules are not asked). */
async function seed(n, startMs, records = ['0-0-' + D]) {
  assert.equal(await commit('owner', [w(QUOTA, { n, start: new Date(startMs), records })]), OK);
}

beforeEach(async () => {
  const r = await fetch(`${FS}/emulator/v1/${DOCS}`, { method: 'DELETE' });
  assert.equal(r.status, OK, 'the Firestore emulator must be running');
  for (const uid of ['alice', 'bob', 'carol']) {
    assert.equal(await commit('owner', [w(`approvals/${uid}`, { state: 'approved' })]), OK);
  }
  assert.equal(await commit('owner', [w(`groups/${G}`, {
    name: 'Trip', memberUids: ['alice', 'bob'], createdBy: 'alice', createdAt: new Date(),
  })]), OK);
});

test('the cap is one number, and the committed rules ship with the gate off (0.5.1 phones still write)', () => {
  assert.equal(CAP, 2000);
  assert.ok(RULES.includes(GATE_OFF), 'recordCapEnforced() is false in the file as committed');
  assert.equal(RULES.split(GATE_OFF).length, 2, 'once');
});

// ---- the gate off (the file as committed) --------------------------------------------------------------------

test('gate off: a record with no counter is still taken (a 0.5.1 phone), and a counted one too', async () => {
  assert.equal(await commit('alice', [recW('alice', rid())]), OK, 'a 0.5.1 phone\'s record');
  const a = rid();
  assert.equal(await commit('alice', [recW('alice', a), counter(1, [a])]), OK, 'a 0.5.2 phone\'s first record');
  assert.equal((await quota()).n, 1);
});

test('a counted write opens a window, then climbs by exactly the records it lists', async () => {
  const a = rid();
  assert.equal(await commit('alice', [recW('alice', a), counter(1, [a])]), OK);
  const q = await quota();
  const ids = [rid(), rid(), rid()];
  assert.equal(await commit('bob', [...ids.map((id) => recW('bob', id)), counter(4, ids, q.start)]), OK, 'another member continues');
  assert.equal((await quota()).n, 4);
});

test('the counter refuses a wrong count, a moved start, a client time and a start that is not the window\'s', async () => {
  const a = rid();
  assert.equal(await commit('alice', [recW('alice', a), counter(2, [a])]), DENIED, 'a new window counts its records');
  assert.equal(await commit('alice', [recW('alice', a), w(QUOTA, { n: 1, start: new Date(), records: [a] })]), DENIED,
    'a new window starts at the server\'s time');
  assert.equal(await commit('alice', [recW('alice', a), counter(1, [a])]), OK);
  const q = await quota();
  const b = rid();
  assert.equal(await commit('alice', [recW('alice', b), counter(3, [b], q.start)]), DENIED, 'n + 2 for one record');
  assert.equal(await commit('alice', [recW('alice', b), counter(1, [b], q.start)]), DENIED, 'n held for one record');
  assert.equal(await commit('alice', [recW('alice', b), counter(2, [b], new Date(Date.now() - 1000))]), DENIED, 'start moved');
  assert.equal(await commit('alice', [recW('alice', b), counter(1, [b])]), DENIED, 'a new window inside the day');
  assert.equal(await commit('alice', [recW('alice', b), counter(2, [b], q.start)]), OK);
});

test('the counter never moves without a record: none written, one that already exists, or a list that is not ids', async () => {
  const a = rid();
  assert.equal(await commit('alice', [counter(1, [a])]), DENIED, 'no record with it');
  assert.equal(await commit('alice', [recW('alice', a), counter(1, [a])]), OK);
  const q = await quota();
  assert.equal(await commit('alice', [counter(2, [a], q.start)]), DENIED, 'a record that is already there');
  const fresh = rid();
  assert.equal(await commit('alice', [recW('alice', fresh), counter(3, [a, fresh], q.start)]), DENIED,
    'the first listed record is already there');
  assert.equal(await commit('alice', [recW('alice', fresh), counter(3, [fresh, a], q.start)]), DENIED,
    'review M3: the last listed record is already there');
  const b = rid();
  assert.equal(await commit('alice', [recW('alice', b), counter(3, [b, b], q.start)]), DENIED, 'the same id twice');
  assert.equal(await commit('alice', [recW('alice', b), counter(2, [], q.start)]), DENIED, 'an empty list');
  assert.equal(await commit('alice', [recW('alice', b), counter(2, [7], q.start)]), DENIED, 'not an id');
  assert.equal(await commit('alice', [recW('alice', b), counter(2, ['groups/x'], q.start)]), DENIED, 'not an id\'s shape');
  const phantom = rid();
  assert.equal(await commit('alice', [recW('alice', b), counter(3, [b, phantom], q.start)]), DENIED,
    'review M3: the last id is created in the request too');
  assert.equal(await commit('alice', [recW('alice', b), counter(3, [b, 'not-an-id'], q.start)]), DENIED,
    'review M3: the last id is an id');
  const odd = () => w(`groups/${G}/records/not-a-record-id`, record('alice', rid()));
  assert.equal(await commit('alice', [recW('alice', b), odd(), counter(3, [b, 'not-a-record-id'], q.start)]), DENIED,
    'review M3: the last id has a record id\'s shape, even when its record is written');
  assert.equal(await commit('alice', [recW('alice', b), odd(), counter(3, ['not-a-record-id', b], q.start)]), DENIED,
    'the first id has a record id\'s shape, even when the last one is right');
  assert.equal(await commit('alice', [recW('alice', b), counter(3, [phantom, b], q.start)]), DENIED,
    'the first id is created in the request, even when the last one is');
  assert.equal(await commit('alice', [w(`groups/${G}/records/not-a-record-id`, record('alice', rid())),
    counter(2, ['not-a-record-id'], q.start)]), DENIED,
    'a record whose id is not a record id\'s shape');
  const many = Array.from({ length: 101 }, rid);
  assert.equal(await commit('alice', [...many.map((id) => recW('alice', id)), counter(102, many, q.start)]), DENIED,
    'more than 100, every one written');
  assert.equal(await commit('alice', [recW('alice', b),
    w(QUOTA, { n: 2, start: q.start, records: [b], note: 'x' })]), DENIED, 'a field the counter does not have');
});

test('only a member writes or reads the counter, only the one named records, and nobody deletes it', async () => {
  const a = rid();
  assert.equal(await commit('carol', [recW('carol', a), counter(1, [a])]), DENIED, 'a stranger');
  assert.equal(await commit('alice', [recW('alice', a), w(`groups/${G}/quota/other`, { n: 1, start: SERVER_TIME, records: [a] })]),
    DENIED, 'another counter name');
  assert.equal(await commit('alice', [recW('alice', a), counter(1, [a])]), OK);
  assert.equal((await read('bob', QUOTA)).status, OK, 'a member reads it');
  assert.equal((await read('carol', QUOTA)).status, DENIED, 'a stranger does not');
  assert.equal(await commit('alice', [{ delete: `${DOCS}/${QUOTA}` }]), DENIED, 'nobody deletes it');
  assert.equal((await quota()).n, 1);
});

test(`the cap: ${CAP} records in a window, then nothing until a day has passed since it began`, async () => {
  await seed(CAP - 1, Date.now() - 60_000);
  const q = await quota();
  const a = rid();
  assert.equal(await commit('alice', [recW('alice', a), counter(CAP, [a], q.start)]), OK, 'the last one of the window');
  const b = rid();
  assert.equal(await commit('alice', [recW('alice', b), counter(CAP + 1, [b], q.start)]), DENIED, 'past the cap');
  assert.equal(await commit('alice', [recW('alice', b), counter(1, [b])]), DENIED, 'a new window inside the day');
  const two = [rid(), rid()];
  await seed(CAP - 1, Date.now() - 60_000);
  const q2 = await quota();
  assert.equal(await commit('alice', [...two.map((id) => recW('alice', id)), counter(CAP + 1, two, q2.start)]), DENIED,
    'two records when one is left');
});

test('a day after the window began, a new one opens; until then a counter under the cap keeps climbing', async () => {
  await seed(CAP, Date.now() - 86_400_000 - 60_000);
  const a = rid();
  assert.equal(await commit('alice', [recW('alice', a), counter(1, [a])]), OK, 'a new window a day later');
  assert.equal((await quota()).n, 1);
  await seed(5, Date.now() - 3 * 86_400_000);
  const q = await quota();
  const b = rid();
  assert.equal(await commit('alice', [recW('alice', b), counter(6, [b], q.start)]), OK, 'an old window under the cap continues');
  const c = rid();
  assert.equal(await commit('alice', [recW('alice', c), counter(2, [c])]), DENIED, 'a new window counts from its records');
  assert.equal(await commit('alice', [recW('alice', c), counter(1, [c])]), OK, 'a new window, a day after the old one began');
});

test('99 records and their counter go up in one request (the phones\' largest chunk)', async () => {
  const ids = Array.from({ length: 99 }, rid);
  assert.equal(await commit('alice', [...ids.map((id) => recW('alice', id)), counter(99, ids)]), OK);
  assert.equal((await quota()).n, 99);
});

test('two counter writes in one request: each must be right on its own (the gate on half proves only the last counts)', async () => {
  const a = rid();
  const b = rid();
  assert.equal(await commit('alice', [recW('alice', a), recW('alice', b), counter(1, [a]), counter(2, [b])]), DENIED,
    'the second is checked against the counter before the request');
  await seed(10, Date.now() - 60_000);
  const q = await quota();
  assert.equal(await commit('alice', [recW('alice', a), recW('alice', b), counter(11, [a], q.start), counter(11, [b], q.start)]),
    OK, 'with the gate off, both writes are right on their own');
  assert.deepEqual((await quota()).records.arrayValue.values.map((v) => v.stringValue), [b], 'the last write wins');
});

// ---- the gate on (the founder's later deploy) -----------------------------------------------------------------

test('gate on', async (t) => {
  await loadRules(RULES.replace(GATE_OFF, GATE_ON));
  t.after(async () => loadRules(RULES));

  await t.test('a record the counter does not list is refused (a 0.5.1 phone, or any client that skips it)', async () => {
    assert.equal(await commit('alice', [recW('alice', rid())]), DENIED);
    const a = rid();
    assert.equal(await commit('alice', [recW('alice', a), counter(1, [a])]), OK, 'counted, it goes');
  });
  await t.test('one counter step admits only the records it lists, however many ride with it', async () => {
    const a = rid();
    const b = rid();
    assert.equal(await commit('alice', [recW('alice', a), recW('alice', b), counter(1, [a])]), DENIED, 'two records, one listed');
    assert.equal(await commit('alice', [recW('alice', b), counter(1, [a])]), DENIED, 'the list names another record');
    assert.equal(await commit('alice', [recW('alice', a), recW('alice', b), counter(2, [a, b])]), OK);
  });
  await t.test('a list left by an earlier write counts nothing: the request must move the counter', async () => {
    const left = rid();
    await seed(1, Date.now() - 60_000, [left]);
    assert.equal(await commit('alice', [recW('alice', left)]), DENIED);
  });
  await t.test('past the cap nothing is taken, counted or not', async () => {
    await seed(CAP, Date.now() - 60_000);
    const q = await quota();
    const a = rid();
    assert.equal(await commit('alice', [recW('alice', a), counter(CAP + 1, [a], q.start)]), DENIED);
    assert.equal(await commit('alice', [recW('alice', a), counter(1, [a])]), DENIED);
    assert.equal(await commit('alice', [recW('alice', a)]), DENIED);
  });
  await t.test('two counter writes in one request admit only the records the last one lists', async () => {
    await seed(10, Date.now() - 60_000);
    const q = await quota();
    const a = rid();
    const b = rid();
    assert.equal(await commit('alice', [recW('alice', a), recW('alice', b), counter(11, [a], q.start), counter(11, [b], q.start)]),
      DENIED, 'a is not in the last list');
  });
  await t.test('review M1: 99 counted records and their counter go up in one request with the gate on', async () => {
    const ids = Array.from({ length: 99 }, rid);
    assert.equal(await commit('alice', [...ids.map((id) => recW('alice', id)), counter(99, ids)]), OK);
    assert.equal((await quota()).n, 99);
  });
  await t.test('personal records are never counted', async () => {
    const a = rid();
    assert.equal(await commit('alice', [w(`users/alice/records/${a}`, record('alice', a))]), OK);
  });
});

after(async () => {
  await loadRules(RULES);
});
