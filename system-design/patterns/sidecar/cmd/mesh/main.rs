//! The demo mesh as a program: the orders sidecar on a fixed address, its
//! app, three inventory replicas with their sidecars and the control plane,
//! all in one process.
//!
//! ```text
//! cargo run --bin mesh -- --addr 127.0.0.1:18109
//! curl http://127.0.0.1:18109/outbound/inventory/items/42      # the app's outbound path
//! curl http://127.0.0.1:18109/orders/7                         # 401: no identity
//! TOKEN=$(curl -s -X POST http://127.0.0.1:18109/admin/demo/token)
//! curl -H "x-mesh-identity: $TOKEN" http://127.0.0.1:18109/orders/7
//! curl -X POST 'http://127.0.0.1:18109/admin/demo/fault?replica=1&mode=fail'
//! curl http://127.0.0.1:18109/admin/clusters
//! curl http://127.0.0.1:18109/metrics
//! curl -X POST http://127.0.0.1:18109/admin/drain              # not ready; the program ends after 5 s
//! ```
//!
//! SIGTERM and Ctrl-C end the program at once: the standard library has no
//! signal handling. A real sidecar starts its drain on SIGTERM.
//!
//! Flags: `--addr HOST:PORT` (the only fixed port), `--replicas N`.
//! The other sidecars and apps listen on ports the OS picks.
//!
//! Author: Animesh Kumar Dubey

use sidecar::lifecycle::Phase;
use sidecar::mesh::{Mesh, MeshOptions};
use std::sync::Arc;
use std::time::{Duration, Instant};

fn usage() -> ! {
    eprintln!("usage: mesh [--addr HOST:PORT] [--replicas N]");
    std::process::exit(2)
}

fn main() {
    let mut opts = MeshOptions::new("127.0.0.1:18109");
    opts.inbound_grace_ms = 5_000;
    let mut args = std::env::args().skip(1);
    while let Some(flag) = args.next() {
        let value = args.next().unwrap_or_else(|| usage());
        match flag.as_str() {
            "--addr" => opts.front_addr = value,
            "--replicas" => {
                opts.replicas = value
                    .parse()
                    .ok()
                    .filter(|n| *n > 0)
                    .unwrap_or_else(|| usage())
            }
            _ => usage(),
        }
    }
    let addr = opts.front_addr.clone();
    let mesh = Arc::new(Mesh::start(opts).unwrap_or_else(|e| {
        eprintln!("cannot start the mesh on {addr}: {e}");
        std::process::exit(1)
    }));
    mesh.install_demo_admin();
    // One JSON access log line per request on stderr, from every sidecar.
    mesh.orders.log_to_stderr(true);
    for r in &mesh.inventory {
        r.sidecar.log_to_stderr(true);
    }
    println!(
        "sidecar demo: orders sidecar on http://{} (config version {}), {} inventory replicas:",
        mesh.addr(),
        mesh.orders.version(),
        mesh.inventory.len()
    );
    for r in &mesh.inventory {
        if let Some(a) = r.addr() {
            println!("  {} sidecar {} -> app {}", r.name, a, r.app_addr());
        }
    }
    // Serve until drained or killed. Every 2 s, push again to a sidecar whose
    // last answer was lost (nothing is sent if there is none).
    let mut last_push = Instant::now();
    while mesh.orders.phase() != Phase::Draining {
        std::thread::sleep(Duration::from_millis(50));
        if last_push.elapsed() >= Duration::from_secs(2) {
            mesh.push();
            last_push = Instant::now();
        }
    }
    // POST /admin/drain, the stand-in for SIGTERM: leave when the grace
    // period is over and the app has nothing in flight.
    mesh.orders
        .wait_until_exit_allowed(Duration::from_millis(20));
    mesh.wait_idle(Duration::from_secs(2));
    println!("drained: the orders sidecar exits");
}
