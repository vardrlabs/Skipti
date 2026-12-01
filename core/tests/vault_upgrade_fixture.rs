// D-264 (advisories, decision 354): RUSTSEC-2026-0459 moved the vault's SQLCipher from 4.14.0
// (SQLite 3.51.3, rusqlite 0.40.2) to 4.20.0 (SQLite 3.54.1, rusqlite 0.43.0). Every phone holds
// a vault written by the older library, so this test opens one: `fixtures/vault-sqlcipher-4.14.0.vault`
// was written by Skrin::open, put_record, save_hlc and kv_set on the pre-upgrade core (commit
// 80664c9e, macOS host, CommonCrypto provider) with the test-only key below, and its SHA-256 is
// pinned so a fixture rewritten by a newer SQLCipher cannot pass unnoticed. The generator is kept
// in the unit's drafts; it is not part of the tree because a regenerated fixture proves nothing.
#![cfg(not(target_arch = "wasm32"))]

use sha2::{Digest, Sha256};
use skipti_core::skrin::{Keystore, MemoryKeystore, Skrin, SkrinError};
use skipti_core::straumr::{Hlc, RecordHeader, RecordType, Scope, RECORD_HEADER_VERSION};
use std::path::{Path, PathBuf};

/// Test-only key of the fixture vault. It protects nothing but this file.
const FIXTURE_KEY: [u8; 32] = [
    0x26, 0x4A, 0xD5, 0x0C, 0x31, 0xE7, 0x9B, 0x48, 0x02, 0xF6, 0x5D, 0xA3, 0x7E, 0x19, 0xC4, 0x60,
    0xB8, 0x2D, 0x93, 0x57, 0xEA, 0x0F, 0x74, 0xC1, 0x3B, 0x86, 0xD9, 0x25, 0x4F, 0xA0, 0x6C, 0x11,
];

/// SHA-256 of the fixture as the pre-upgrade core wrote it (re-derived with `shasum -a 256`).
const FIXTURE_SHA256: &str = "8a6057cd298ecdab2437a60bda03537054ac02fed9d1b698993fdfd231a371cf";

const GROUP: [u8; 16] = [0x47; 16];

fn fixture_path() -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/fixtures/vault-sqlcipher-4.14.0.vault")
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

/// A private copy of the fixture: opening a vault may write to it (migrations, journal), and the
/// committed file must stay exactly as the old library wrote it.
struct Copy {
    path: PathBuf,
}

impl Copy {
    fn new(tag: &str) -> Copy {
        let bytes = std::fs::read(fixture_path()).expect("fixture vault is present");
        assert_eq!(
            hex(&Sha256::digest(&bytes)),
            FIXTURE_SHA256,
            "the fixture is no longer the file SQLCipher 4.14.0 wrote"
        );
        let mut path = std::env::temp_dir();
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        path.push(format!(
            "skipti-fixture-{tag}-{}-{nanos}.vault",
            std::process::id()
        ));
        std::fs::write(&path, &bytes).unwrap();
        Copy { path }
    }
}

impl Drop for Copy {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.path);
        for ext in ["-journal", "-wal", "-shm"] {
            let mut p = self.path.clone().into_os_string();
            p.push(ext);
            let _ = std::fs::remove_file(PathBuf::from(p));
        }
    }
}

fn keystore(key: &[u8; 32]) -> MemoryKeystore {
    let ks = MemoryKeystore::default();
    ks.provision(key).unwrap();
    ks
}

fn header(rt: RecordType, scope: Scope, millis: u64, counter: u32, dev: u8) -> RecordHeader {
    RecordHeader {
        version: RECORD_HEADER_VERSION,
        record_type: rt,
        scope,
        epoch: 0,
        hlc: Hlc {
            millis,
            counter,
            device_id: [dev; 16],
        },
        author_device_id: [dev; 16],
        nonce_session: [0x5A, 0x01, 0x02, dev],
        flags: 0,
    }
}

fn expected_records() -> Vec<(RecordHeader, Vec<u8>)> {
    vec![
        (
            header(RecordType::Expense, Scope::Personal, 1_764_000_000_000, 0, 0xA1),
            br#"{"description":"Groceries","amount_minor":4250,"currency":"USD"}"#.to_vec(),
        ),
        (
            header(RecordType::Expense, Scope::Group(GROUP), 1_764_000_060_000, 1, 0xA1),
            br#"{"description":"Dinner at Lucia's","amount_minor":12000,"currency":"USD","split":"equal"}"#
                .to_vec(),
        ),
        (
            header(RecordType::Settlement, Scope::Group(GROUP), 1_764_000_120_000, 0, 0xB2),
            br#"{"from":"Sam","to":"Alex","amount_minor":6000,"currency":"USD"}"#.to_vec(),
        ),
    ]
}

fn pragma_text(conn: &rusqlite::Connection, name: &str) -> String {
    conn.query_row(&format!("PRAGMA {name}"), [], |r| {
        Ok(match r.get_ref(0)? {
            rusqlite::types::ValueRef::Integer(i) => i.to_string(),
            rusqlite::types::ValueRef::Text(t) => String::from_utf8_lossy(t).into_owned(),
            other => format!("{other:?}"),
        })
    })
    .unwrap()
}

#[test]
fn a_vault_written_by_sqlcipher_4_14_opens_and_reads_back_every_row() {
    let copy = Copy::new("read");
    let ks = keystore(&FIXTURE_KEY);
    {
        let skrin = Skrin::open(&copy.path, &ks).expect("the old vault opens with its key");
        assert_eq!(skrin.schema_version().unwrap(), 2);
        assert_eq!(skrin.all_records().unwrap(), expected_records());
        let hlc = skrin.load_hlc(&[0xA1; 16]).unwrap().expect("hlc row");
        assert_eq!((hlc.millis, hlc.counter), (1_764_000_120_000, 2));
        assert_eq!(
            skrin.kv_get("cursor/pulled").unwrap(),
            Some(42u64.to_be_bytes().to_vec())
        );
        assert_eq!(
            skrin.kv_get("money.default-currency").unwrap(),
            Some(b"USD".to_vec())
        );

        // The upgraded library writes into the old file, and both read back after a reopen.
        skrin
            .put_record(
                &header(
                    RecordType::Expense,
                    Scope::Personal,
                    1_764_000_180_000,
                    0,
                    0xC3,
                ),
                br#"{"description":"Coffee","amount_minor":450,"currency":"USD"}"#,
            )
            .unwrap();
    }
    let again = Skrin::open(&copy.path, &ks).unwrap();
    let rows = again.all_records().unwrap();
    assert_eq!(rows.len(), 4);
    assert_eq!(rows[..3].to_vec(), expected_records());
}

#[test]
fn the_old_vault_keeps_sqlcipher_4_cipher_settings() {
    // Raw-key form, as Skrin keys it. The page format must be SQLCipher 4's defaults, unchanged.
    let copy = Copy::new("settings");
    let conn = rusqlite::Connection::open(&copy.path).unwrap();
    conn.execute_batch(&format!("PRAGMA key='x''{}''';", hex(&FIXTURE_KEY)))
        .unwrap();
    let tables: i64 = conn
        .query_row("SELECT count(*) FROM sqlite_master", [], |r| r.get(0))
        .unwrap();
    assert!(tables > 0);
    let version = pragma_text(&conn, "cipher_version");
    assert!(version.starts_with("4."), "{version}");
    assert_eq!(pragma_text(&conn, "cipher_page_size"), "4096");
    assert_eq!(pragma_text(&conn, "kdf_iter"), "256000");
    assert_eq!(pragma_text(&conn, "cipher_hmac_algorithm"), "HMAC_SHA512");
    assert_eq!(
        pragma_text(&conn, "cipher_kdf_algorithm"),
        "PBKDF2_HMAC_SHA512"
    );
    assert_eq!(pragma_text(&conn, "cipher_plaintext_header_size"), "0");
    // The host provider: CommonCrypto on Apple, the system OpenSSL on Linux (CI). The phones'
    // providers are checked on the built libraries (CommonCrypto on iOS, vendored OpenSSL on
    // Android), not here.
    let provider = pragma_text(&conn, "cipher_provider");
    if cfg!(target_vendor = "apple") {
        assert_eq!(provider, "commoncrypto");
    } else if cfg!(target_os = "linux") {
        assert_eq!(provider, "openssl");
    }
}

#[test]
fn the_old_vault_refuses_a_wrong_key_and_is_left_untouched() {
    let copy = Copy::new("wrongkey");
    let before = std::fs::read(&copy.path).unwrap();
    let mut wrong = FIXTURE_KEY;
    wrong[31] ^= 0x01;
    match Skrin::open(&copy.path, &keystore(&wrong)) {
        Err(SkrinError::WrongKey) => {}
        other => panic!("expected WrongKey, got {:?}", other.map(|_| ())),
    }
    assert_eq!(
        std::fs::read(&copy.path).unwrap(),
        before,
        "a refused key never rewrites the vault"
    );
    // And the true key still opens it afterwards.
    Skrin::open(&copy.path, &keystore(&FIXTURE_KEY)).unwrap();
}
