// D-199 (the Firebase plan's unit 9): what Firebase Hosting serves on the
// invite domain. Pure: the files in firebase/public and the `hosting` section
// of firebase.json are read and checked against each other and against what
// the apps declare (the iOS entitlement and team, the Android package and
// intent filter), so neither side can drift alone. The live deploy is checked
// with curl (docs/CLOUD-SECURITY.md §8).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { createRequire } from 'node:module';

const read = (path) => readFileSync(new URL(path, import.meta.url), 'utf8');
// D-254: hosting is two targets, `main` (the invite domain, as before) and `admin` (the approval page's own site).
const hosting = JSON.parse(read('../firebase.json')).hosting;
const config = hosting.find((t) => t.target === 'main');
const admin = hosting.find((t) => t.target === 'admin');
const page = read('../public/join/index.html');
const missing = read('../public/404.html');
const privacy = read('../public/privacy/index.html');
const aasa = JSON.parse(read('../public/.well-known/apple-app-site-association'));
const links = JSON.parse(read('../public/.well-known/assetlinks.json'));

const headersFor = (source) => {
  const rule = config.headers.find((h) => h.source === source);
  assert.ok(rule, `a header rule for ${source}`);
  return Object.fromEntries(rule.headers.map((h) => [h.key, h.value]));
};
const FINGERPRINT = /^([0-9A-F]{2}:){31}[0-9A-F]{2}$/;
const DOMAIN = 'skipti.vardrlabs.com';
// Code scanning (CodeQL js/bad-tag-filter, js/incomplete-sanitization, 2026-10-25): script tags are matched in any case
// and with anything before the end tag's `>` (browsers end a script at `</script foo>`); every `<script` opening is
// counted; text put into a RegExp has every special character escaped.
const SCRIPT_TAG = /<script\b([^>]*)>([\s\S]*?)<\/script\b[^>]*>/gi;
const scriptOpenings = (html) => (html.match(/<script\b/gi) || []).length;
const escapeRegExp = (text) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

test('the join page runs only its one pinned script and loads nothing from anywhere', () => {
  const scripts = [...page.matchAll(SCRIPT_TAG)];
  assert.equal(scripts.length, 1);
  assert.equal(scriptOpenings(page), 1, 'no other script tag, in any case or form');
  assert.equal(scripts[0][1].trim(), '', 'inline, no src');
  const hash = createHash('sha256').update(scripts[0][2], 'utf8').digest('base64');
  // Re-derived in Python for D-159 and again for D-199: EFFNKyFe…NK0=.
  assert.equal(hash, 'EFFNKyFe2EdoRLOiKfYH+4N8e7wmD/iLcH9toZ+3NK0=');
  for (const source of ['/join', '/join/**']) {
    assert.ok(headersFor(source)['Content-Security-Policy'].includes(`script-src 'sha256-${hash}'`), source);
  }
  for (const html of [page, missing]) {
    assert.doesNotMatch(html, /\s(src|href)\s*=|<link|@import|url\(/i, 'no external resource');
  }
  assert.doesNotMatch(missing, /<script/i, 'the 404 page has no script');
});

test('every path gets one policy: the join page its own, everything else none that runs code', () => {
  assert.equal(config.public, 'public');
  assert.deepEqual(config.rewrites, [
    { source: '/join', destination: '/join/index.html' },
    { source: '/privacy', destination: '/privacy/index.html' },
  ]);
  assert.equal(config.headers[0].source, '**', 'the catch-all first, so later rules replace it');
  const all = headersFor('**');
  assert.match(all['Content-Security-Policy'], /^default-src 'none';/);
  assert.doesNotMatch(all['Content-Security-Policy'], /script-src/);
  for (const source of ['**', '/join', '/join/**']) {
    const h = headersFor(source);
    assert.equal(h['Referrer-Policy'], 'no-referrer', source);
    assert.match(h['Content-Security-Policy'], /frame-ancestors 'none'/, source);
  }
  assert.equal(headersFor('/join')['Content-Security-Policy'], headersFor('/join/**')['Content-Security-Policy']);
  for (const source of ['/.well-known/apple-app-site-association', '/.well-known/assetlinks.json']) {
    assert.equal(headersFor(source)['Content-Type'], 'application/json', source);
  }
  assert.ok(!config.ignore.some((g) => g.includes('.*')), 'dot folders (.well-known) are deployed');
});

test('the iOS app-link file names exactly this app, for /join only, as the app declares', () => {
  const project = read('../../ios/Skipti.xcodeproj/project.pbxproj');
  const team = [...new Set([...project.matchAll(/DEVELOPMENT_TEAM = (\w+);/g)].map((m) => m[1]))];
  assert.deepEqual(team, ['27GK2T7UCT']);
  assert.ok(project.includes('PRODUCT_BUNDLE_IDENTIFIER = com.vardrlabs.skipti;'));
  assert.deepEqual(Object.keys(aasa), ['applinks'], 'no webcredentials since passkeys left (D-192)');
  assert.deepEqual(aasa.applinks.details.map((d) => d.appIDs), [['27GK2T7UCT.com.vardrlabs.skipti']]);
  assert.deepEqual(aasa.applinks.details[0].components.map((c) => c['/']), ['/join']);
  const entitlements = read('../../ios/Skipti/Skipti.entitlements');
  const domains = [...entitlements.matchAll(/<string>((applinks|webcredentials):[^<]+)<\/string>/g)].map((m) => m[1]);
  assert.deepEqual(domains, [`applinks:${DOMAIN}`]);
});

test('the Android app-link file names exactly this app and its signing keys, for every link the app claims', () => {
  assert.equal(links.length, 1);
  const [only] = links;
  assert.deepEqual(only.relation, ['delegate_permission/common.handle_all_urls']);
  assert.equal(only.target.namespace, 'android_app');
  const gradle = read('../../android/app/build.gradle.kts');
  assert.equal(only.target.package_name, gradle.match(/applicationId = "([^"]+)"/)[1]);
  const prints = only.target.sha256_cert_fingerprints;
  // D-199, corrected 2026-10-13: Play's current key, its previous key (installs from before the rotation), upload.
  assert.equal(prints.length, 3);
  assert.equal(new Set(prints).size, 3);
  for (const p of prints) assert.match(p, FINGERPRINT);
  const manifest = read('../../android/app/src/main/AndroidManifest.xml');
  assert.match(manifest, new RegExp(`android:autoVerify="true">[\\s\\S]*?android:host="${escapeRegExp(DOMAIN)}" android:path="/join"`));
});

test("the README's fingerprints are the ones the domain serves", () => {
  const readme = read('../../README.md');
  const listed = [...readme.matchAll(/`((?:[0-9A-F]{2}:){31}[0-9A-F]{2})`/g)].map((m) => m[1]);
  assert.deepEqual(listed.sort(), [...links[0].target.sha256_cert_fingerprints].sort());
});

test('the privacy policy is one plain page: no script, nothing from elsewhere, versioned, filled in', () => {
  assert.doesNotMatch(privacy, /<script/i);
  assert.doesNotMatch(privacy, /\s(src|href)\s*=|<link|@import|url\(/i, 'no external resource');
  assert.match(privacy, /Version \d+, \d{1,2} [A-Z][a-z]+ \d{4}\./, 'versioned and dated (SPEC §12.3)');
  assert.doesNotMatch(privacy, /\{\{|\}\}/, 'no placeholder left');
  // D-244 (ADR-0043): the settings line the founder chose, and the version it brought (his pop-up, 2026-10-20).
  assert.ok(privacy.includes('<li>Your app settings: theme, light or dark, text size, Less motion, haptics, app icon and default currency, so your other phones match.</li>'), 'the settings line');
  assert.ok(privacy.includes('Version 5, 1 December 2026.'), "version 5: D-264's push address while waiting and the Test Lab flag");
  assert.doesNotMatch(privacy, /Version 4, 24 October 2026\./, 'not the old version line');
  // D-273 (decision 405, ADR-0044; Version 5, amended before its deploy): the attestation services are named.
  assert.ok(privacy.includes("<li>Apple on an iPhone, or Google on an Android phone, which checks that the app talking to SKIPTI's cloud is the\n    real SKIPTI app on a real phone (App Attest or DeviceCheck on an iPhone, Play Integrity on Android). This happens\n    only with an account, and the check carries none of your ledger.</li>"), 'the attestation line');
  // Decision 328 (2026-10-24): iPhone asks Apple and Google for no email (ADR-0035, scope openid); Android's Google
  // sign-in token carries it. The page says exactly that, and never that every sign-in gives us an email.
  assert.ok(privacy.includes('On an Android phone, Google also tells us the\n  email address of the Google account you choose; on an iPhone we ask for no email and get none.'), 'the sign-in email line');
  assert.doesNotMatch(privacy, /they tell us an account id and the email address/, 'not the Version 3 claim');
  // D-264 (Version 5): while a request waits, the cloud also keeps one push address (approvalTokens, deleted at the
  // decision or with the account), and an Android phone says whether it is a Firebase Test Lab phone.
  assert.ok(privacy.includes("<li>Approval: while SKIPTI is in early testing, a new account waits for our approval before anything else on this list is kept in the cloud. To decide, we see the name you show others, your sign-in email if Apple or Google gave one, and whether you use an iPhone or an Android phone. An Android phone also tells us whether it says it is one of the test phones in Google's Firebase Test Lab. While you wait, we keep an address for one notification that tells you that you are approved. It is kept apart from everything else, and it is deleted once we decide, or with your account. \"Ask for approval\" only opens your own email app with a message you can read before sending; it reaches us as any email does.</li>"), 'the approval line, with D-266\'s Ask for approval (Version 5, amended before its deploy)');
  assert.doesNotMatch(privacy, /waits for our approval before anything else is kept in the cloud/, 'not the Version 4 claim');
  assert.ok(privacy.includes('While a new account waits for approval, the only notification it can get is the\n  one that says "You\'re approved".'), 'the approved notification');
  // The strict catch-all CSP (no script) is the one it is served with.
  assert.ok(!config.headers.some((h) => h.source.startsWith('/privacy')), 'no looser policy for the page');
  assert.match(privacy, /not end to end/, 'states its own limit (SPEC §14.6)');
});

// ---- D-254: the admin page's own Hosting site (decisions 228, 229; design section 6). ----

const adminPage = read('../admin/index.html');
const adminMissing = read('../admin/404.html');
const adminScripts = [...adminPage.matchAll(SCRIPT_TAG)];
const adminScript = adminScripts.length === 1 ? adminScripts[0][2] : '';
const shellKotlin = read('../../android/app/src/main/java/com/vardrlabs/skipti/FirebaseConfig.kt');
const shellSwift = read('../../ios/Skipti/App/FirebaseConfig.swift');
const constant = (name) => {
  const found = [...adminScript.matchAll(new RegExp(`const ${name} = "([^"]*)";`, 'g'))];
  assert.equal(found.length, 1, `one ${name} in the admin page`);
  return found[0][1];
};

test('hosting is exactly two targets, main and admin, mapped to their sites in .firebaserc', () => {
  assert.ok(Array.isArray(hosting));
  assert.deepEqual(hosting.map((t) => t.target), ['main', 'admin']);
  assert.equal(admin.public, 'admin');
  const rc = JSON.parse(read('../.firebaserc'));
  assert.equal(rc.projects.default, 'skipti-26');
  assert.deepEqual(rc.targets, { 'skipti-26': { hosting: { main: ['skipti-26'], admin: ['skipti-26-admin'] } } });
  // The admin site serves only its own folder: none of the invite domain's files, rewrites or app links.
  assert.equal(admin.rewrites, undefined);
  assert.equal(admin.redirects, undefined);
});

test('the admin site sends one strict policy on every path, its script pinned by hash', () => {
  assert.deepEqual(admin.headers.map((h) => h.source), ['**'], 'one rule, every path, nothing loosens it');
  const h = Object.fromEntries(admin.headers[0].headers.map((x) => [x.key, x.value]));
  assert.deepEqual(Object.keys(h).sort(), ['Cache-Control', 'Content-Security-Policy', 'Referrer-Policy',
    'X-Content-Type-Options', 'X-Robots-Tag']);
  assert.equal(adminScripts.length, 1, 'exactly one script');
  assert.equal(scriptOpenings(adminPage), 1, 'no other script tag, in any case or form');
  assert.equal(adminScripts[0][1].trim(), '', 'inline, no src');
  const hash = createHash('sha256').update(adminScript, 'utf8').digest('base64');
  // Re-derived in Python for D-264's fix wave (.drafts/052/u1/t2/csp.py): BjydmUeW…xtY=.
  assert.equal(hash, 'BjydmUeWasX0SyMlVLtkPKSJmWp5cKQQNwkH/rxaxtY=');
  assert.equal(h['Content-Security-Policy'],
    `default-src 'none'; script-src 'sha256-${hash}'; style-src 'unsafe-inline'; font-src 'self'; ` +
    'connect-src https://identitytoolkit.googleapis.com https://us-central1-skipti-26.cloudfunctions.net; ' +
    "img-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
  // D-264: the one addition is the site's own fonts. Nothing else is widened: each directive and its exact sources.
  const policy = Object.fromEntries(h['Content-Security-Policy'].split(';').map((d) => d.trim().split(/\s+/))
    .map(([name, ...sources]) => [name, sources]));
  assert.deepEqual(policy, {
    'default-src': ["'none'"], 'script-src': [`'sha256-${hash}'`], 'style-src': ["'unsafe-inline'"],
    'font-src': ["'self'"],
    'connect-src': ['https://identitytoolkit.googleapis.com', 'https://us-central1-skipti-26.cloudfunctions.net'],
    'img-src': ["'none'"], 'base-uri': ["'none'"], 'form-action': ["'none'"], 'frame-ancestors': ["'none'"],
  });
  assert.doesNotMatch(h['Content-Security-Policy'], /\*|\bhttps?:(?!\/\/)|data:|blob:|unsafe-eval|strict-dynamic/,
    'no wildcard, bare scheme, data:, blob: or eval');
  assert.equal(h['Referrer-Policy'], 'no-referrer');
  assert.equal(h['X-Content-Type-Options'], 'nosniff');
  assert.equal(h['X-Robots-Tag'], 'noindex, nofollow');
  assert.equal(h['Cache-Control'], 'no-store');
});

test('the admin pages load nothing, and the script reaches only Google sign-in, Auth and the callable', () => {
  // D-264: the only url() is a font of this site's own /fonts/ (the font test pins which); taken out, the old check
  // still finds nothing.
  const withFonts = adminPage.replace(adminScripts[0][0], '');
  const fontUrls = [...withFonts.matchAll(/url\(([^)]*)\)/g)].map((m) => m[1]);
  assert.equal(fontUrls.length, 5);
  for (const u of fontUrls) assert.match(u, /^"\/fonts\/IBMPlex(Sans|Mono)-[A-Za-z]+\.ttf"$/, u);
  const markup = withFonts.replace(/url\("\/fonts\/IBMPlex(Sans|Mono)-[A-Za-z]+\.ttf"\)/g, '');
  for (const html of [markup, adminMissing]) {
    assert.doesNotMatch(html, /\s(src|href|action)\s*=|<link|<img|<iframe|<form|@import|url\(/i, 'no external resource');
    assert.doesNotMatch(html, /\son[a-z]+\s*=/i, 'no inline handler');
  }
  assert.doesNotMatch(adminMissing, /<script/i, 'the 404 page has no script');
  const origins = new Set([...adminPage.matchAll(/https?:\/\/[^\s"'`<>)\\]+/g)].map((m) => new URL(m[0]).origin));
  assert.deepEqual([...origins].sort(), [
    'http://127.0.0.1:5001', 'https://accounts.google.com',
    'https://identitytoolkit.googleapis.com', 'https://securetoken.google.com',
    'https://us-central1-skipti-26.cloudfunctions.net',
  ]);
  // securetoken.google.com is never fetched: it is the emulator token's `iss` claim, its only occurrence.
  assert.deepEqual([...adminPage.matchAll(/.{6}https:\/\/securetoken\.google\.com/g)].map((m) => m[0]),
    ['iss: "https://securetoken.google.com']);
  // User data never reaches HTML parsing (names and emails come from other people) or lasting storage.
  assert.doesNotMatch(adminScript, /innerHTML|outerHTML|insertAdjacentHTML|document\.write|eval\(|new Function/);
  assert.doesNotMatch(adminScript, /localStorage|indexedDB|document\.cookie/);
  assert.match(adminScript, /history\.replaceState\(null, "", location\.pathname\)/, 'the fragment is cleared');
  assert.match(adminScript, /sessionStorage\.removeItem\(ROUND_TRIP\)/, 'the round trip is removed on return');
});

// D-264: the redesign's two faces come from the admin site itself (CSP font-src 'self'): IBM's unmodified files, the
// very ones the apps ship (native/fonts, pinned by scripts/licences.py), never a subset (the OFL's reserved name).
const ADMIN_FONTS = ['IBMPlexMono-Medium.ttf', 'IBMPlexMono-Regular.ttf', 'IBMPlexSans-Medium.ttf',
  'IBMPlexSans-Regular.ttf', 'IBMPlexSans-SemiBold.ttf'];

test("D-264: the admin site serves IBM Plex Sans and Mono itself, the apps' own files, as fonts with nosniff", () => {
  assert.deepEqual(readdirSync(new URL('../admin/fonts/', import.meta.url)).sort(), ADMIN_FONTS, 'exactly the five');
  const licences = read('../../scripts/licences.py');
  const sha = (path) => createHash('sha256').update(readFileSync(new URL(path, import.meta.url))).digest('hex');
  for (const name of ADMIN_FONTS) {
    const pinned = licences.match(new RegExp(`"${escapeRegExp(name)}": "([0-9a-f]{64})"`));
    assert.ok(pinned, `licences.py pins ${name}`);
    assert.equal(sha(`../admin/fonts/${name}`), pinned[1], `${name} is IBM's file, unmodified`);
    assert.equal(sha(`../admin/fonts/${name}`), sha(`../../native/fonts/${name}`), `${name} is the apps' own`);
  }
  // Served as a font: the pinned CLI's Hosting server (superstatic) names a file's type from its extension through
  // mime-types (its responder.js), and the admin target's one header rule, `**`, sends nosniff on every path.
  const hostingRequire = createRequire(new URL('../node_modules/superstatic/lib/responder.js', import.meta.url));
  assert.equal(hostingRequire('mime-types').contentType('.ttf'), 'font/ttf');
  const h = Object.fromEntries(admin.headers[0].headers.map((x) => [x.key, x.value]));
  assert.equal(admin.headers[0].source, '**');
  assert.equal(h['X-Content-Type-Options'], 'nosniff');
  // Each face once, at its weight, swapped in when it arrives, over a system face until then.
  const faces = [...adminPage.matchAll(/@font-face \{([^}]*)\}/g)].map((m) => m[1].replace(/\s+/g, ' ').trim());
  assert.deepEqual(faces.map((f) => [f.match(/font-family: "([^"]+)"/)[1], f.match(/font-weight: (\d+)/)[1],
    f.match(/url\("\/fonts\/([^"]+)"\)/)[1]]), [
    ['IBM Plex Sans', '400', 'IBMPlexSans-Regular.ttf'], ['IBM Plex Sans', '500', 'IBMPlexSans-Medium.ttf'],
    ['IBM Plex Sans', '600', 'IBMPlexSans-SemiBold.ttf'], ['IBM Plex Mono', '400', 'IBMPlexMono-Regular.ttf'],
    ['IBM Plex Mono', '500', 'IBMPlexMono-Medium.ttf'],
  ]);
  for (const f of faces) {
    assert.match(f, /font-display: swap;/, f);
    assert.match(f, /font-style: normal;/, f);
    assert.match(f, /format\("truetype"\)/, f);
  }
  assert.match(adminPage, /--sans: "IBM Plex Sans", [^;]*, sans-serif;/, 'a system fallback for the body face');
  assert.match(adminPage, /--mono: "IBM Plex Mono", [^;]*, monospace;/, 'and for the mono face');
});

test('emulator mode exists only behind the localhost check', () => {
  const guard = 'const LOCAL = location.hostname === "localhost" || location.hostname === "127.0.0.1";';
  assert.equal(adminScript.split(guard).length, 2, 'the guard, once');
  assert.equal([...adminScript.matchAll(/\bLOCAL\s*=/g)].length, 1, 'nothing else sets it');
  // The Functions emulator's URL is the true arm of the LOCAL conditional, production's its other arm. Sign-in has
  // no emulator arm: emulator mode builds an unsigned token itself, and only behind the check.
  assert.match(adminScript, /const SIGN_IN = "https:\/\/identitytoolkit\.googleapis\.com\/v1\/accounts:signInWithIdp\?key=" \+ API_KEY;/);
  assert.match(adminScript, /const CALLABLE = LOCAL\s*\? "http:\/\/127\.0\.0\.1:5001\/skipti-26\/us-central1\/adminApprovals"\s*: "https:\/\/us-central1-skipti-26\.cloudfunctions\.net\/adminApprovals";/);
  assert.equal([...adminScript.matchAll(/127\.0\.0\.1:\d+/g)].length, 1, 'no other emulator address');
  assert.match(adminScript, /function startEmulator\(\) \{\s*if \(!LOCAL\) return;/, 'the unsigned token is built only on localhost');
  assert.equal([...adminScript.matchAll(/alg: "none"/g)].length, 1, 'one unsigned token, in startEmulator');
  assert.ok(adminScript.indexOf('alg: "none"') > adminScript.indexOf('function startEmulator()'));
  // Its claims are the Functions emulator tests' own (functions.test.mjs idToken): the typed id is sub and user_id.
  assert.match(adminScript, /iss: "https:\/\/securetoken\.google\.com\/" \+ PROJECT, aud: PROJECT, iat: now, exp: now \+ 3600, auth_time: now,\s*sub: uid, user_id: uid, firebase: \{ sign_in_provider: "google\.com", identities: \{\} \},/);
  assert.match(adminPage, /<input id="test-uid" type="text" value="emulator-admin"/, 'prefilled with the emulator admin id');
  // The test-uid form is shown only in emulator mode, and the Google token is only accepted off it.
  assert.match(adminScript, /if \(LOCAL\) \{\s*\$\("local"\)\.hidden = false;\s*\$\("google-sign-in"\)\.hidden = true;\s*\$\("emulator-sign-in"\)\.hidden = false;\s*\}/);
  assert.match(adminPage, /<div class="field" id="emulator-sign-in" hidden>/, 'hidden until the check shows it');
  assert.match(adminScript, /if \(!LOCAL && fragment && /);
});

test("the admin page signs in with the apps' own public values, and checks the round trip", () => {
  assert.equal(constant('API_KEY'), shellKotlin.match(/const val API_KEY = "([^"]+)"/)[1]);
  assert.match(constant('API_KEY'), /^AIza/);
  assert.equal(constant('WEB_CLIENT_ID'), shellKotlin.match(/const val WEB_CLIENT_ID = "([^"]+)"/)[1]);
  const project = shellKotlin.match(/const val PROJECT_ID = "([^"]+)"/)[1];
  assert.equal(project, shellSwift.match(/static let projectID = "([^"]+)"/)[1]);
  assert.equal(constant('PROJECT'), project);
  assert.ok(adminScript.includes(`https://us-central1-${project}.cloudfunctions.net/adminApprovals`));
  assert.ok(adminScript.includes(`http://127.0.0.1:5001/${project}/us-central1/adminApprovals`));
  assert.equal(constant('GOOGLE_AUTH'), 'https://accounts.google.com/o/oauth2/v2/auth');
  assert.match(adminScript, /response_type: "id_token",/);
  assert.match(adminScript, /scope: "openid email",/);
  assert.match(adminScript, /redirect_uri: location\.origin \+ "\/",/);
  assert.match(adminScript, /params\.get\("state"\) !== saved\.state/, 'state checked');
  assert.match(adminScript, /claims\.nonce !== saved\.nonce/, 'nonce checked');
  assert.match(adminScript, /crypto\.getRandomValues/, 'state and nonce are random');
});

test('the admin pages are public text: no em or en dash', () => {
  for (const html of [adminPage, adminMissing]) assert.doesNotMatch(html, /[\u2013\u2014]|\\u201[34]/);
});

// D-254 fix wave M1: the migration runs again whenever asked, so its banner
// shows while any profile has no decision (the list's toMigrate), never only
// until the first run's marker exists.
test('the migration banner shows while profiles wait for it, not until the first run', () => {
  assert.match(adminScript, /\$\("migrate"\)\.hidden = n === 0;/);
  assert.doesNotMatch(adminScript, /r\.migrated/, 'the marker decides nothing on the page');
});

// ---- D-254 look fixes 4 and 5, D-264's redesign: the admin page's script, run. A small stand-in DOM (no dependency)
// holds the page's elements by id; the script runs in its own context on localhost (emulator mode), signs in, and
// lists `LISTED`. The stand-in callable records every action and answers as the server does. ----

class Node {
  constructor(tag, id = null, hidden = false, act = false) {
    Object.assign(this, { tag, id, hidden, children: [], attrs: {}, dataset: {}, listeners: {}, className: '', type: '',
      disabled: false, value: '', tabIndex: 0 });
    if (act) this.dataset.act = '1';
    this._text = '';
  }
  get textContent() { return this._text + this.children.map((c) => c.textContent).join(''); }
  set textContent(t) { this._text = String(t); this.children = []; }
  append(...nodes) { this.children.push(...nodes); }
  replaceChildren(...nodes) { this._text = ''; this.children = nodes; }
  setAttribute(k, v) { this.attrs[k] = String(v); }
  getAttribute(k) { return this.attrs[k] ?? null; }
  addEventListener(type, fn) { (this.listeners[type] ??= []).push(fn); }
  fire(type, key = '') { for (const fn of this.listeners[type] ?? []) fn.call(this, { type, key, preventDefault() {} }); }
  focus() { Node.focused = this; }
  scrollIntoView() {}
  all() { return [this, ...this.children.flatMap((c) => c.all())]; }
}

const MIN = 60000;
const NOW = Date.UTC(2026, 9, 21, 12, 0, 0);
const LISTED = {
  pending: [
    { uid: 'aaaaaaaaaaaaaaaaaaaaaaaaaaa111', state: 'pending', requestedAt: NOW - 30000, name: 'Al', platform: 'ios', provider: 'apple.com' },
    { uid: 'rrrrrrrrrrrrrrrrrrrrrrrrrrr901', state: 'pending', requestedAt: NOW - 35000, platform: 'android', provider: 'google.com', robot: true },
    { uid: 'bbbbbbbbbbbbbbbbbbbbbbbbbbb222', state: 'pending', requestedAt: NOW - 40000, name: 'Al', platform: 'ios', email: 'al@example.com' },
    { uid: 'ccccccccccccccccccccccccccc333', state: 'pending', requestedAt: NOW - 50000, platform: 'android' },
    { uid: 'rrrrrrrrrrrrrrrrrrrrrrrrrrr902', state: 'pending', requestedAt: NOW - 55000, platform: 'android', provider: 'google.com', robot: true },
    { uid: 'ddddddddddddddddddddddddddd444', state: 'pending', requestedAt: NOW - 50000, platform: 'android' },
  ],
  approved: [{ uid: 'eeeeeeeeeeeeeeeeeeeeeeeeeee555', state: 'approved', requestedAt: NOW - 9 * MIN, decidedAt: NOW - 30000, decidedBy: 'admin', platform: 'ios' }],
  denied: [{ uid: 'fffffffffffffffffffffffffffABC', state: 'denied', requestedAt: NOW - 9 * MIN, decidedAt: NOW - 30000, decidedBy: 'admin', platform: 'android', robot: true }],
  migrated: true, toMigrate: 0,
};
const ROBOT_ENDS = ['rrr901', 'rrr902'];

const settle = async () => { for (let i = 0; i < 10; i += 1) await new Promise((r) => setImmediate(r)); };

async function runAdminPage({ hold = false } = {}) {
  const byId = new Map();
  for (const m of adminPage.replace(adminScripts[0][0], '').matchAll(/<([a-z0-9]+)\b([^>]*)\bid="([^"]+)"([^>]*)>/g)) {
    const attrs = m[2] + m[4];
    const node = new Node(m[1], m[3], /\shidden\b/.test(attrs), /\sdata-act="1"/.test(attrs));
    const value = attrs.match(/\svalue="([^"]*)"/);
    if (value) node.value = value[1];
    byId.set(m[3], node);
  }
  const made = [];
  const clock = { now: NOW };
  const timers = [];
  const calls = [];
  const waiting = [];
  class FakeDate extends Date {
    constructor(...a) { super(...(a.length ? a : [clock.now])); }
    static now() { return clock.now; }
  }
  const store = new Map();
  const answer = (data) => {
    if (data.action === 'list') return structuredClone(LISTED);
    if (data.action === 'decide') return { ok: true };
    if (data.action === 'denyRobots') return { denied: 2 };
    if (data.action === 'migrate') return { approved: 0 };
    throw new Error(`unexpected action ${data.action}`);
  };
  const context = {
    document: {
      getElementById: (id) => byId.get(id) ?? null,
      createElement: (tag) => { const n = new Node(tag); made.push(n); return n; },
      querySelectorAll: (sel) => {
        assert.equal(sel, 'button[data-act]');
        return [...byId.values(), ...made].filter((n) => n.dataset.act);
      },
    },
    location: { hostname: 'localhost', hash: '', pathname: '/', origin: 'http://localhost:5002', assign() {} },
    history: { replaceState() {} },
    sessionStorage: { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, v), removeItem: (k) => store.delete(k) },
    navigator: { clipboard: { writeText: () => Promise.resolve() } },
    fetch: async (url, init) => {
      const { data } = JSON.parse(init.body);
      calls.push(data);
      if (hold && data.action !== 'list') await new Promise((r) => waiting.push(r));
      return { ok: true, json: async () => ({ result: answer(data) }) };
    },
    setInterval: (fn, ms) => { timers.push({ fn, ms }); return timers.length; },
    clearInterval() {},
    setTimeout: () => 0,
    clearTimeout() {},
    Date: FakeDate, TextEncoder, TextDecoder, URLSearchParams, btoa, atob, crypto: globalThis.crypto,
  };
  const { runInNewContext } = await import('node:vm');
  runInNewContext(adminScript, context);
  byId.get('emulator').fire('click');
  await settle();
  assert.equal(byId.get('view-list').hidden, false, 'the list is shown');
  const shown = (id) => byId.get(id).all();
  const actButtons = () => [...byId.values(), ...made].filter((n) => n.dataset.act);
  const release = async () => { while (waiting.length) waiting.shift()(); await settle(); };
  return { byId, clock, timers, calls, made, shown, actButtons, release };
}

const labelsIn = (nodes) => nodes.filter((n) => n.tag === 'button' && n.dataset.act).map((b) => b.getAttribute('aria-label'));

test('D-264: test robots are listed apart, never in Waiting, and the chips count each list', async () => {
  const { byId, shown } = await runAdminPage();
  const waitingText = byId.get('waiting-list').textContent;
  for (const end of ROBOT_ENDS) assert.ok(!waitingText.includes(end), `robot ${end} not in Waiting`);
  assert.equal(shown('waiting-list').filter((n) => n.className === 'card').length, 4, 'the four people');
  const robots = shown('robot-list').filter((n) => n.tag === 'li');
  assert.deepEqual(robots.map((li) => li.textContent),
    ['account ending rrr901Test Lab phone · asked just now', 'account ending rrr902Test Lab phone · asked just now']);
  assert.deepEqual(['c-wait', 'c-robot', 'c-ok', 'c-no'].map((id) => byId.get(id).textContent), ['4', '2', '1', '1']);
  assert.equal(byId.get('chip-robots').getAttribute('aria-label'), '2 test robots');
  assert.equal(byId.get('chip-waiting').className, 'chip hot');
  assert.equal(byId.get('robot-acts').hidden, false);
  assert.equal(byId.get('robot-deny').textContent, 'Deny all 2');
  // A waiting card: the phone, the provider, the account ending, the email or its absence, the time asked.
  const first = shown('waiting-list').find((n) => n.className === 'card');
  assert.deepEqual(first.all().filter((n) => n.className === 'fact' || n.className === 'fact id').map((n) => n.textContent),
    ['iPhone', 'Apple', 'account ending aaa111', 'no email shared']);
  assert.ok(first.all().some((n) => n.className === 'ago' && n.textContent === 'asked just now'));
  assert.ok(shown('waiting-list').some((n) => n.textContent === 'al@example.com'));
});

test('D-264: Deny all asks in the page first; Keep calls nothing; Deny them calls denyRobots once, then lists', async () => {
  const { byId, calls, release } = await runAdminPage({ hold: true });
  const before = calls.length;
  byId.get('robot-deny').fire('click');
  assert.equal(byId.get('robot-confirm').hidden, false, 'the confirm opens');
  assert.equal(byId.get('robot-deny').hidden, true);
  assert.equal(byId.get('robot-ask').textContent, 'Deny 2 test robot accounts?');
  assert.equal(Node.focused, byId.get('robot-yes'), 'focus on Deny them');
  byId.get('robot-keep').fire('click');
  assert.equal(byId.get('robot-confirm').hidden, true, 'Keep closes it');
  assert.equal(Node.focused, byId.get('robot-deny'), 'focus back on Deny all');
  assert.equal(calls.length, before, 'opening and keeping call nothing');
  byId.get('robot-deny').fire('click');
  byId.get('robot-yes').fire('click');
  byId.get('robot-yes').fire('click');
  assert.deepEqual(calls.slice(before), [{ action: 'denyRobots' }], 'one call, the second click is refused while busy');
  await release();
  assert.deepEqual(calls.slice(before), [{ action: 'denyRobots' }, { action: 'list' }]);
  assert.equal(byId.get('toast').textContent, '2 test robots denied.');
  assert.equal(Node.focused, byId.get('r-title'), 'focus on the robots heading');
});

test('D-254 look fix 4: every action button has a label no other button shares, Decided in both tabs', async () => {
  const { byId, shown } = await runAdminPage();
  const approvedTab = [...labelsIn(shown('waiting-list')), ...labelsIn(shown('decided-list'))];
  assert.equal(approvedTab.length, 4 * 2 + 1);
  byId.get('tab-denied').fire('click');
  assert.equal(byId.get('tab-denied').getAttribute('aria-selected'), 'true');
  assert.equal(byId.get('decided-list').getAttribute('aria-labelledby'), 'tab-denied');
  const labels = [...approvedTab, ...labelsIn(shown('decided-list'))];
  assert.equal(labels.length, 4 * 2 + 1 + 1);
  assert.equal(new Set(labels).size, labels.length, `unique: ${JSON.stringify(labels)}`);
  assert.ok(labels.includes('Approve Al, iPhone, account ending aaa111'));
  assert.ok(labels.includes('Deny Al, iPhone, account ending bbb222'));
  assert.ok(labels.includes('Approve No name yet, Android, account ending ccc333'));
  assert.ok(labels.includes('Deny No name yet, Android, account ending ddd444'));
  assert.ok(labels.includes('Deny No name yet, iPhone, account ending eee555'));
  assert.ok(labels.includes('Approve No name kept, Android, account ending fffABC'), 'a denial keeps no name');
  assert.ok(!labels.some((l) => ROBOT_ENDS.some((end) => l.includes(end))), 'no robot has a button of its own');
  assert.match(byId.get('decided-list').textContent, /account ending fffABC · Android · test robot · denied just now/);
});

test('D-264: a decision calls decide for that account, then lists; every action waits while one is in flight', async () => {
  const { byId, calls, shown, actButtons, release } = await runAdminPage({ hold: true });
  const before = calls.length;
  const approve = shown('waiting-list').find((n) => n.getAttribute?.('aria-label') === 'Approve Al, iPhone, account ending aaa111');
  approve.fire('click');
  assert.deepEqual(calls.slice(before), [{ action: 'decide', uid: 'aaaaaaaaaaaaaaaaaaaaaaaaaaa111', state: 'approved' }]);
  const all = actButtons();
  assert.ok(all.length >= 4 * 2 + 1 + 3 + 2, 'cards, rows, Refresh, Deny all, migrate, the confirm');
  assert.ok(all.every((b) => b.disabled), 'busy: every action is disabled');
  approve.fire('click');
  byId.get('refresh').fire('click');
  assert.equal(calls.length, before + 1, 'nothing else is called while busy');
  await release();
  assert.deepEqual(calls.slice(before + 1), [{ action: 'list' }]);
  assert.ok(actButtons().every((b) => !b.disabled), 'free again');
  assert.equal(byId.get('toast').textContent, 'Al approved.');
  assert.equal(Node.focused, byId.get('w-title'), 'focus on the Waiting heading, not lost with the row');
  // The Decided rows' reverse action: Deny an approved account.
  const deny = shown('decided-list').find((n) => n.getAttribute?.('aria-label') === 'Deny No name yet, iPhone, account ending eee555');
  deny.fire('click');
  assert.deepEqual(calls.at(-1), { action: 'decide', uid: 'eeeeeeeeeeeeeeeeeeeeeeeeeee555', state: 'denied' });
  await release();
  assert.equal(byId.get('toast').textContent, 'Account ending eee555 denied.');
  assert.equal(Node.focused, byId.get('d-title'));
});

test('D-264: the Decided search finds by name or account ending, in any case; signing out clears the page', async () => {
  const { byId, shown } = await runAdminPage();
  const find = byId.get('find');
  const rows = () => shown('decided-list').filter((n) => n.className === 'n2').map((n) => n.textContent);
  assert.deepEqual(rows(), ['No name yet']);
  find.value = 'EE555';
  find.fire('input');
  assert.deepEqual(rows(), ['No name yet']);
  find.value = 'zzz';
  find.fire('input');
  assert.deepEqual(rows(), []);
  assert.equal(byId.get('decided-list').textContent, 'Nobody matches.');
  byId.get('tab-denied').fire('click');
  find.value = 'fffabc';
  find.fire('input');
  assert.deepEqual(rows(), ['No name kept']);
  byId.get('sign-out').fire('click');
  // D-264 fix wave: the next sign-in opens as a first one does, with no search left and the Approved tab.
  assert.equal(find.value, '', 'the search is cleared');
  assert.equal(byId.get('tab-approved').getAttribute('aria-selected'), 'true', 'back on Approved');
  assert.equal(byId.get('tab-denied').getAttribute('aria-selected'), 'false');
  assert.equal(byId.get('view-out').hidden, false);
  assert.equal(byId.get('view-list').hidden, true);
  assert.equal(byId.get('who').hidden, true);
  assert.equal(byId.get('waiting-list').textContent, 'Nobody is waiting. A new sign-up emails you.');
  assert.ok(!byId.get('robot-list').textContent.includes('rrr9'), 'no robot left on the page');
  assert.equal(Node.focused, byId.get('out-title'));
});

test("D-264 fix wave: Deny them is described by its question, and a two-part heading reads as two phrases", () => {
  assert.match(adminPage, /<button class="b deny" id="robot-yes" [^>]*\baria-describedby="robot-ask"[^>]*>Deny them<\/button>/);
  assert.match(adminPage, /<span id="robot-ask"><\/span>/, 'the question it names exists');
  // A screen reader reads a heading's text run together; the hidden ", " keeps the two parts apart.
  const read = [...adminPage.matchAll(/<h2 class="kicker"[^>]*>([\s\S]*?)<\/h2>/g)].map((m) => m[1].replace(/<[^>]+>/g, ''));
  assert.deepEqual(read, ['Waiting for you, newest first', "Google's test robots, no alert sent", 'Decided']);
  assert.match(adminPage, /\.vh \{ position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset\(50%\);/,
    'seen by no one, read by a screen reader');
  assert.equal([...adminPage.matchAll(/<span class="vh">, <\/span>/g)].length, 2);
});

test('D-254 look fix 5: relative times are worked out again every minute, and when a tab redraws the list', async () => {
  const { byId, clock, timers, shown } = await runAdminPage();
  const times = (id, cls) => shown(id).filter((n) => n.className === cls).map((n) => n.textContent);
  assert.deepEqual(times('waiting-list', 'ago'), ['asked just now', 'asked just now', 'asked just now', 'asked just now']);
  assert.match(times('decided-list', 'm')[0], /approved just now$/);
  const minute = timers.filter((t) => t.ms === MIN);
  assert.equal(minute.length, 1, 'one timer, every minute');
  clock.now += 5 * MIN;
  minute[0].fn();
  assert.equal(times('waiting-list', 'ago')[0], 'asked 5\u00a0min ago', 'the minute timer');
  assert.match(times('decided-list', 'm')[0], /approved 5\u00a0min ago$/);
  assert.match(byId.get('robot-list').textContent, /Test Lab phone · asked 5\u00a0min ago/);
  // Between ticks, opening a tab draws its rows with the time now.
  clock.now += 2 * MIN;
  byId.get('tab-denied').fire('click');
  assert.match(times('decided-list', 'm')[0], /denied 7\u00a0min ago$/, 'the denied tab');
  clock.now += MIN;
  byId.get('tabs').fire('keydown', 'ArrowLeft');
  assert.equal(byId.get('tab-approved').getAttribute('aria-selected'), 'true', 'arrow keys move between the tabs');
  assert.equal(Node.focused, byId.get('tab-approved'));
  assert.match(times('decided-list', 'm')[0], /approved 8\u00a0min ago$/, 'the other tab too');
  // The number never wraps away from its unit: a non-breaking space, minutes and hours alike.
  clock.now += 2 * 60 * MIN;
  minute[0].fn();
  assert.equal(times('waiting-list', 'ago')[0], 'asked 2\u00a0h ago', 'hours too');
  assert.equal(timers.filter((t) => t.ms === MIN).length, 1, 'still one timer');
});
