//! Command suite: the programs under `cmd/` run as a user runs them.
//!
//! - the server binary: every flag it accepts (each set is started against
//!   an address that is already taken, so it parses everything, builds the
//!   service and then reports the busy address), the flags and values it
//!   rejects, and real starts that answer HTTP until they are killed, never
//!   repeat a ticket afterwards, and do not need a log that can be written;
//! - the `golden` example writes exactly the committed
//!   `tests/regression/golden` files;
//! - the `loadtest` example finishes and exits 0.
//!
//! Run with `make test-cmd` or `cargo test --test cmd`.
//!
//! Author: Animesh Kumar Dubey

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStdout, Command, Output, Stdio};
use std::sync::OnceLock;
use std::time::Duration;

const MANIFEST_DIR: &str = env!("CARGO_MANIFEST_DIR");

// ---- this lesson's programs ------------------------------------------------

const SERVER: &str = env!("CARGO_BIN_EXE_idserver");
/// Flags the server accepts; each set is also started on a busy address.
const VALID: &[&[&str]] = &[&["--datacenter", "1", "--worker", "7"]];
/// Flags or values the server refuses (exit 2).
const BAD: &[&[&str]] = &[
    &["--bogus", "1"],
    &["--datacenter", "x"],
    &["--worker", "x"],
    &["--datacenter", "99"],
    &["--tickets"],
];
const BUSY_ERR: &str = "cannot listen on";
/// Flags for the real start, what its first line says and a path that answers 200.
const START: &[&str] = &["--datacenter", "2", "--worker", "3"];
const STARTED: &str = "idserver (datacenter 2, worker 3) listening on http://";
const HEALTH: &str = "/healthz";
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
        let dir = TempDir::new("busy");
        let (code, _, err) = run(Command::new(SERVER)
            .args(*args)
            .args(["--addr", &addr, "--tickets"])
            .arg(dir.0.join("ticket-data")));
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
    let dir = TempDir::new("start");
    let server = Running::start(&dir, Stdio::null());
    let answer = http_get(&server.addr, HEALTH);
    assert!(
        server.first.contains(STARTED),
        "first line {:?} lacks {STARTED:?}",
        server.first
    );
    assert!(answer.starts_with("HTTP/1.1 200"), "GET {HEALTH}: {answer}");
}

/// The bug: the ticket counters lived in the server's memory, so every
/// restart handed out 1, 3, 5, ... again. Here the server is killed (it gets
/// no chance to save anything on the way out) and started again, and then a
/// second one runs beside it on the same folder.
#[test]
fn server_never_repeats_a_ticket_after_a_kill_or_beside_a_second_one() {
    let dir = TempDir::new("tickets");
    let mut seen = HashSet::new();
    let mut take = |server: &Running| {
        for id in tickets(&server.addr, 700) {
            assert!(seen.insert(id.clone()), "ticket {id} issued twice");
        }
    };
    for _ in 0..3 {
        let server = Running::start(&dir, Stdio::null());
        take(&server);
        take(&server);
    }
    let (a, b) = (
        Running::start(&dir, Stdio::null()),
        Running::start(&dir, Stdio::null()),
    );
    for _ in 0..5 {
        take(&a);
        take(&b);
    }
}

/// The bug: the log line went out with `eprintln!`, which panics when it
/// cannot be written, so a full log disk stopped every endpoint. The reading
/// end of this server's stderr is closed, so every write to it fails.
#[test]
fn server_answers_when_its_log_cannot_be_written() {
    let dir = TempDir::new("log");
    let mut server = Running::start(&dir, Stdio::piped());
    drop(server.child.stderr.take());
    for _ in 0..2 {
        let answer = http_get(&server.addr, "/snowflake");
        assert!(answer.starts_with("HTTP/1.1 200"), "{answer:?}");
    }
}

#[test]
fn server_refuses_to_start_without_a_place_for_its_ticket_counters() {
    let dir = TempDir::new("no-place");
    let file = dir.0.join("a-file");
    fs::write(&file, "").expect("write");
    let (code, _, err) = run(Command::new(SERVER).arg("--tickets").arg(&file));
    assert_eq!(code, Some(1), "{err}");
    assert!(err.contains("cannot keep the ticket counters in"), "{err}");
}

/// A folder of this test's own, removed when the test ends.
struct TempDir(PathBuf);

impl TempDir {
    fn new(test: &str) -> Self {
        let dir = std::env::temp_dir().join(format!("idserver-{test}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir(&dir).expect("temp dir");
        TempDir(dir)
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

/// A server started on a free port; dropping it kills it.
struct Running {
    child: Child,
    /// Kept open: the server's stdout must stay writable.
    _stdout: BufReader<ChildStdout>,
    first: String,
    addr: String,
}

impl Running {
    fn start(dir: &TempDir, stderr: Stdio) -> Self {
        let mut child = Command::new(SERVER)
            .args(START)
            .args(["--addr", "127.0.0.1:0", "--tickets"])
            .arg(dir.0.join("ticket-data"))
            .stdout(Stdio::piped())
            .stderr(stderr)
            .spawn()
            .expect("start the server");
        let mut first = String::new();
        let mut stdout = BufReader::new(child.stdout.take().expect("stdout"));
        stdout.read_line(&mut first).expect("read the first line");
        let addr = printed_addr(&first);
        Running {
            child,
            _stdout: stdout,
            first,
            addr,
        }
    }
}

impl Drop for Running {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
    }
}

fn tickets(addr: &str, count: usize) -> Vec<String> {
    let answer = http_get(addr, &format!("/ticket?count={count}"));
    let ids: Vec<String> = answer
        .split("\r\n\r\n")
        .nth(1)
        .expect("a body")
        .split('"')
        .filter(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
        .map(str::to_string)
        .collect();
    assert_eq!(ids.len(), count, "{answer}");
    ids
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
