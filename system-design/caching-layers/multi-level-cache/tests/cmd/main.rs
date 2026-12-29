//! Command suite: the programs under `cmd/` run as a user runs them.
//!
//! - the server binary: every flag it accepts (each set is started against
//!   an address that is already taken, so it parses everything, builds the
//!   service and then reports the busy address), the flags and values it
//!   rejects, and a real start that answers HTTP until it is killed;
//! - the `golden` example writes exactly the committed
//!   `tests/regression/golden` files;
//! - the `scenarios` example prints the same JSON as those files;
//! - the `loadtest` example finishes and exits 0.
//!
//! Run with `make test-cmd` or `cargo test --test cmd`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, HashMap};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Command, Output, Stdio};
use std::sync::OnceLock;
use std::time::Duration;

const MANIFEST_DIR: &str = env!("CARGO_MANIFEST_DIR");

// ---- this lesson's programs ------------------------------------------------

const SERVER: &str = env!("CARGO_BIN_EXE_cache-service");
/// Flags the server accepts; each set is also started on a busy address.
const VALID: &[&[&str]] = &[
    &[
        "--no-coalesce",
        "--no-invalidation",
        "--instances",
        "2",
        "--l1-capacity",
        "10",
        "--l1-ttl-ms",
        "100",
        "--l1-policy",
        "lru",
        "--l2-nodes",
        "2",
        "--l2-replicas",
        "1",
        "--db-latency-ms",
        "1",
    ],
    &["--l1-policy", "slru"],
    &["--l1-policy", "w-tinylfu"],
];
/// Flags or values the server refuses (exit 2).
const BAD: &[&[&str]] = &[
    &["--bogus", "1"],
    &["--addr"],
    &["--l1-policy", "x"],
    &["--instances", "x"],
];
const BUSY_ERR: &str = "cannot listen on";
/// Flags for the real start, what its first line says and a path that answers 200.
const START: &[&str] = &["--instances", "2"];
const STARTED: &str = "multi-level cache service listening on http://";
const HEALTH: &str = "/health";
/// Argument sets for the load test example.
const LOADTEST: &[&[&str]] = &[&["--sim"], &[]];

// ---- helpers ---------------------------------------------------------------

/// `target/<profile>/examples`, next to the `deps` folder this test runs from.
/// Every example's executable, built if needed. A plain `cargo test` builds
/// the examples before it runs any test; `cargo test --tests` (what `cargo
/// llvm-cov` runs) and `cargo test --test <suite>` do not. So this runs
/// `cargo build --examples` into the target folder of this test binary, with
/// the flags this test was built with (instrumented ones under `cargo
/// llvm-cov`), and takes each executable's path from cargo's JSON messages.
fn example_binaries() -> &'static HashMap<String, PathBuf> {
    static BINARIES: OnceLock<HashMap<String, PathBuf>> = OnceLock::new();
    BINARIES.get_or_init(|| {
        let exe = std::env::current_exe().expect("test binary path");
        // target/<profile> above this test binary: target/debug/deps/<test>,
        // or target/debug/build/<package>/<hash>/out/<test> with cargo's
        // newer build-dir layout.
        let profile_dir = exe
            .ancestors()
            .find(|p| {
                p.file_name()
                    .is_some_and(|n| n == "debug" || n == "release")
            })
            .expect("target/<profile> above the test binary");
        let mut build = Command::new(std::env::var("CARGO").unwrap_or_else(|_| "cargo".into()));
        build
            .args(["build", "--quiet", "--examples", "--message-format=json"])
            .arg("--manifest-path")
            .arg(Path::new(MANIFEST_DIR).join("Cargo.toml"))
            .arg("--target-dir")
            .arg(profile_dir.parent().expect("target dir"));
        if profile_dir.file_name().is_some_and(|p| p == "release") {
            build.arg("--release");
        }
        let out = build.stderr(Stdio::inherit()).output().expect("run cargo");
        assert!(out.status.success(), "cargo build --examples failed");
        String::from_utf8_lossy(&out.stdout)
            .lines()
            .filter(|l| l.contains(r#""reason":"compiler-artifact""#))
            .filter(|l| l.contains(r#""kind":["example"]"#))
            .filter_map(|l| {
                let name = json_string(l.split(r#""target":{"#).nth(1)?, "name")?;
                Some((name, PathBuf::from(json_string(l, "executable")?)))
            })
            .collect()
    })
}

/// The value of the first `"key":"..."` in a line of cargo's JSON output
/// (the names and paths read here contain no escaped characters).
fn json_string(json: &str, key: &str) -> Option<String> {
    let start = json.find(&format!("\"{key}\":\""))? + key.len() + 4;
    Some(json[start..].split('"').next()?.to_string())
}

fn example(name: &str) -> Command {
    let path = example_binaries()
        .get(name)
        .unwrap_or_else(|| panic!("cargo built no example named {name}"));
    let mut cmd = Command::new(path);
    cmd.current_dir(MANIFEST_DIR);
    cmd
}

fn run(cmd: &mut Command) -> (Option<i32>, String, String) {
    let Output {
        status,
        stdout,
        stderr,
    } = cmd.output().expect("run program");
    (
        status.code(),
        String::from_utf8_lossy(&stdout).into_owned(),
        String::from_utf8_lossy(&stderr).into_owned(),
    )
}

fn golden_dir() -> PathBuf {
    Path::new(MANIFEST_DIR)
        .join("tests")
        .join("regression")
        .join("golden")
}

fn golden_files(dir: &Path) -> BTreeMap<String, String> {
    fs::read_dir(dir)
        .unwrap_or_else(|e| panic!("list {}: {e}", dir.display()))
        .map(|e| e.expect("directory entry").path())
        .filter(|p| p.extension().is_some_and(|x| x == "json"))
        .map(|p| {
            let name = p
                .file_stem()
                .expect("file name")
                .to_string_lossy()
                .into_owned();
            (name, fs::read_to_string(&p).expect("read golden file"))
        })
        .collect()
}

/// The `http://host:port` the server printed on its first line.
fn printed_addr(line: &str) -> String {
    let start = line
        .find("http://")
        .unwrap_or_else(|| panic!("no address in {line:?}"))
        + 7;
    line[start..]
        .chars()
        .take_while(|c| !c.is_whitespace() && !matches!(c, ')' | ',' | ';'))
        .collect()
}

fn http_get(addr: &str, path: &str) -> String {
    let mut s = TcpStream::connect(addr).expect("connect to the server");
    s.set_read_timeout(Some(Duration::from_secs(10)))
        .expect("timeout");
    write!(
        s,
        "GET {path} HTTP/1.1\r\nHost: {addr}\r\nConnection: close\r\n\r\n"
    )
    .expect("send");
    let mut out = String::new();
    s.read_to_string(&mut out).expect("read the answer");
    out
}

// ---- the server binary -----------------------------------------------------

#[test]
fn server_accepts_every_flag_and_reports_a_busy_address() {
    let busy = TcpListener::bind("127.0.0.1:0").expect("bind");
    let addr = busy.local_addr().expect("addr").to_string();
    for args in VALID {
        let (code, _, err) = run(Command::new(SERVER).args(*args).args(["--addr", &addr]));
        assert_eq!(
            code,
            Some(1),
            "{args:?} on a busy address: exit {code:?}, stderr {err}"
        );
        assert!(
            err.contains(BUSY_ERR),
            "{args:?}: stderr {err:?} lacks {BUSY_ERR:?}"
        );
    }
}

#[test]
fn server_rejects_bad_flags() {
    for args in BAD {
        let (code, out, err) = run(Command::new(SERVER).args(*args));
        assert_eq!(
            code,
            Some(2),
            "{args:?}: exit {code:?}, stdout {out}, stderr {err}"
        );
        assert!(!err.trim().is_empty(), "{args:?}: no message on stderr");
    }
    let (_, _, err) = run(Command::new(SERVER).arg("--bogus").arg("1"));
    assert!(
        err.contains("usage:"),
        "an unknown flag does not print the usage: {err:?}"
    );
}

#[test]
fn server_answers_http_until_killed() {
    let mut child = Command::new(SERVER)
        .args(START)
        .args(["--addr", "127.0.0.1:0"])
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .expect("start the server");
    let mut first = String::new();
    BufReader::new(child.stdout.take().expect("stdout"))
        .read_line(&mut first)
        .expect("read the first line");
    let answer = http_get(&printed_addr(&first), HEALTH);
    child.kill().expect("stop the server");
    child.wait().expect("wait for the server");
    assert!(
        first.contains(STARTED),
        "first line {first:?} lacks {STARTED:?}"
    );
    assert!(answer.starts_with("HTTP/1.1 200"), "GET {HEALTH}: {answer}");
}

/// `eprintln!` panics when nobody reads the other end any more, for example
/// after a crash of the log collector. The client still gets its answer.
#[test]
fn server_answers_when_nobody_reads_its_log() {
    let mut child = Command::new(SERVER)
        .args(START)
        .args(["--addr", "127.0.0.1:0"])
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .expect("start the server");
    drop(child.stderr.take());
    let mut first = String::new();
    BufReader::new(child.stdout.take().expect("stdout"))
        .read_line(&mut first)
        .expect("read the first line");
    let answers = [(); 2].map(|_| http_get(&printed_addr(&first), HEALTH));
    child.kill().expect("stop the server");
    child.wait().expect("wait for the server");
    for answer in answers {
        assert!(answer.starts_with("HTTP/1.1 200"), "GET {HEALTH}: {answer}");
    }
}

// ---- the examples ----------------------------------------------------------

#[test]
fn golden_example_writes_the_committed_files() {
    let out = std::env::temp_dir().join(format!(
        "{}-golden-{}",
        env!("CARGO_PKG_NAME"),
        std::process::id()
    ));
    let _ = fs::remove_dir_all(&out);
    let (code, stdout, err) = run(example("golden").arg(&out));
    assert_eq!(code, Some(0), "golden: {err}");
    let (want, got) = (golden_files(&golden_dir()), golden_files(&out));
    assert!(
        stdout.lines().count() == got.len() && stdout.starts_with("wrote "),
        "golden printed:\n{stdout}"
    );
    fs::remove_dir_all(&out).expect("clean up");
    assert_eq!(
        want.keys().collect::<Vec<_>>(),
        got.keys().collect::<Vec<_>>(),
        "different golden files"
    );
    for (name, text) in &want {
        assert!(&got[name] == text, "{name}.json differs from the committed file (run `make golden` if the change is intended)");
    }
}

#[test]
fn loadtest_example_passes() {
    for args in LOADTEST {
        let (code, out, err) = run(example("loadtest").args(*args));
        assert_eq!(code, Some(0), "loadtest {args:?} failed:\n{out}\n{err}");
        assert!(!out.trim().is_empty(), "loadtest {args:?} printed nothing");
    }
}

#[test]
fn scenarios_example_prints_the_golden_json() {
    let want = golden_files(&golden_dir());
    let (code, out, err) = run(&mut example("scenarios"));
    assert_eq!(code, Some(0), "scenarios: {err}");
    let mut seen = 0;
    for block in out.split("== ").skip(1) {
        let (name, rest) = block.split_once('\n').expect("a name line");
        let json = rest.split("\nran ").next().expect("JSON");
        let golden = want
            .get(name)
            .unwrap_or_else(|| panic!("no golden file for {name}"));
        assert_eq!(
            json.trim_end(),
            golden.trim_end(),
            "{name} differs from its golden file"
        );
        seen += 1;
    }
    assert_eq!(
        seen,
        want.len(),
        "scenarios printed {seen} examples:\n{out}"
    );
    assert!(
        out.ends_with(&format!("ran {seen} examples\n")),
        "last line:\n{out}"
    );
    let (code, _, err) = run(example("scenarios").arg("no-such-example"));
    assert_eq!(code, Some(1));
    assert!(err.contains("no example matches"), "{err}");
}
