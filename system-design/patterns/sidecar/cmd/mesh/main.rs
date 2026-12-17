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
//! ```
//!
//! Flags: `--addr HOST:PORT` (the only fixed port), `--replicas N`.
//! The other sidecars and apps listen on ports the OS picks.
//!
//! Author: Animesh Kumar Dubey

use sidecar::mesh::{Mesh, MeshOptions};
use std::sync::Arc;

fn usage() -> ! {
    eprintln!("usage: mesh [--addr HOST:PORT] [--replicas N]");
    std::process::exit(2)
}

fn main() {
    let mut opts = MeshOptions::new("127.0.0.1:18109");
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
    loop {
        std::thread::park(); // serve until the process is killed
    }
}
