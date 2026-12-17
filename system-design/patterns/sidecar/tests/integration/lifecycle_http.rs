//! The two ordering bugs of a sidecar, over real HTTP, each with its fix.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{call, get, header, mesh, wait_until};
use sidecar::config::encode;
use sidecar::http::{send_with_deadline, Handler, Request, Response, Server};
use sidecar::identity::{spiffe, AuthzPolicy, IDENTITY_HEADER};
use sidecar::lifecycle::{ExitPolicy, Phase};
use sidecar::mesh::demo_keys;
use sidecar::proxy::{Sidecar, SidecarConfig};
use std::net::SocketAddr;
use std::sync::{Arc, OnceLock};
use std::thread;
use std::time::Duration;

/// An app that waits `delay_ms`, then calls inventory through its sidecar
/// (like a request that does some work before its outbound call).
fn slow_app(sidecar: Arc<OnceLock<SocketAddr>>, delay_ms: u64) -> Handler {
    Arc::new(move |_: &Request| {
        thread::sleep(Duration::from_millis(delay_ms));
        let Some(&addr) = sidecar.get() else {
            return Response::error(502, "no sidecar");
        };
        match send_with_deadline(
            addr,
            "GET",
            "/outbound/inventory/items/1",
            &[],
            "",
            Duration::from_secs(5),
        ) {
            Ok((200, _, body)) => Response::json(200, body),
            Ok((s, _, _)) => Response::error(502, &format!("inventory answered {s}")),
            Err(e) => Response::error(502, &format!("outbound call failed: {}", e.as_str())),
        }
    })
}

/// A pod (app + sidecar) whose sidecar has no config yet.
fn pod(delay_ms: u64, exit: ExitPolicy) -> (Arc<Sidecar>, Server, Server) {
    let cell = Arc::new(OnceLock::new());
    let app = Server::start("127.0.0.1:0", slow_app(cell.clone(), delay_ms)).unwrap();
    let mut cfg = SidecarConfig::new("orders-9", &spiffe("shop", "orders"), demo_keys());
    cfg.app = Some(app.local_addr());
    cfg.authz = AuthzPolicy::allow("/", &["*"]);
    cfg.exit = exit;
    let sc = Arc::new(Sidecar::new(cfg));
    let server = Server::start("127.0.0.1:0", sc.clone().handler()).unwrap();
    cell.set(server.local_addr()).unwrap();
    (sc, server, app)
}

#[test]
fn an_app_that_calls_out_before_its_sidecar_is_ready_gets_503_nc() {
    let m = mesh();
    let (sc, server, _app) = pod(0, ExitPolicy::WhenAppDone { max_ms: 5_000 });
    let addr = server.local_addr();
    // The bug: the app starts at the same time as the sidecar and calls out
    // at once. The sidecar is up (live) but has no routes yet.
    assert_eq!(get(addr, "/health").0, 200);
    assert_eq!(get(addr, "/ready").0, 503);
    let r = get(addr, "/outbound/inventory/items/1");
    assert_eq!((r.0, header(&r, "x-mesh-flags")), (503, Some("NC")));
    // The fix: hold the app until /ready answers 200 (Istio's
    // holdApplicationUntilProxyStarts, a native sidecar's startup probe).
    let mut snap = m.snapshot();
    snap.version = 1;
    let pusher = {
        let sc = sc.clone();
        thread::spawn(move || {
            thread::sleep(Duration::from_millis(50));
            sc.apply_config(&encode(&snap))
        })
    };
    wait_until("sidecar ready", || get(addr, "/ready").0 == 200);
    assert!(matches!(
        pusher.join().unwrap(),
        sidecar::config::Applied::Ack(1)
    ));
    assert_eq!(get(addr, "/outbound/inventory/items/1").0, 200);
}

/// Start a request into the pod and return a handle to its answer.
fn request_in_flight(addr: SocketAddr) -> thread::JoinHandle<u16> {
    let token = demo_keys().mint(&spiffe("shop", "frontend"), now_ms(), 60_000);
    thread::spawn(move || call(addr, "GET", "/report", &[(IDENTITY_HEADER, &token)]).0)
}

fn now_ms() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap()
        .as_millis() as u64
}

#[test]
fn a_sidecar_that_exits_before_its_app_drains_breaks_the_requests_in_flight() {
    let m = mesh();
    let mut snap = m.snapshot();
    snap.version = 1;
    let (sc, server, _app) = pod(300, ExitPolicy::Immediately);
    sc.apply_config(&encode(&snap));
    let addr = server.local_addr();
    let pending = request_in_flight(addr);
    wait_until("the request is in the app", || sc.inbound_active() == 1);
    // SIGTERM: the sidecar exits at once. The app is still working on the
    // request; when it makes its outbound call there is no proxy left.
    sc.begin_drain();
    sc.wait_until_exit_allowed(Duration::from_millis(5));
    server.shutdown();
    assert_eq!(pending.join().unwrap(), 502, "the in-flight request failed");
    assert_eq!(sc.phase(), Phase::Stopped);
}

#[test]
fn a_sidecar_that_drains_until_the_app_is_done_breaks_nothing() {
    let m = mesh();
    let mut snap = m.snapshot();
    snap.version = 1;
    let (sc, server, _app) = pod(300, ExitPolicy::WhenAppDone { max_ms: 10_000 });
    sc.apply_config(&encode(&snap));
    let addr = server.local_addr();
    let pending = request_in_flight(addr);
    wait_until("the request is in the app", || sc.inbound_active() == 1);
    sc.begin_drain();
    // Draining: not ready (so endpoints stop sending), new inbound refused
    // after the grace period (0 here), outbound still served.
    assert_eq!(get(addr, "/ready").0, 503);
    let token = demo_keys().mint(&spiffe("shop", "frontend"), now_ms(), 60_000);
    let late = call(addr, "GET", "/report", &[(IDENTITY_HEADER, &token)]);
    assert_eq!(
        (late.0, header(&late, "x-mesh-flags")),
        (503, Some("DRAIN"))
    );
    sc.wait_until_exit_allowed(Duration::from_millis(5));
    server.shutdown();
    assert_eq!(
        pending.join().unwrap(),
        200,
        "the in-flight request finished"
    );
}
