//! A small mesh in one process: the demo that `make run` starts and the
//! integration tests and the HTTP load test use.
//!
//! ```text
//!  client ──> orders sidecar (fixed port, 18109 in make run)
//!               │ inbound: verify identity, authz ──> orders app (port 0)
//!               │                                       │ GET /outbound/inventory/items/{id}
//!               │ outbound: route, pick, sign, retry <──┘
//!               ├──> inventory-0 sidecar ──> inventory-0 app
//!               ├──> inventory-1 sidecar ──> inventory-1 app
//!               └──> inventory-2 sidecar ──> inventory-2 app
//!  control plane (in process): pushes each sidecar its scoped config over
//!  HTTP (POST /admin/config) and records the ACK or NACK.
//! ```
//!
//! Every port except the orders sidecar's is chosen by the OS. Startup
//! follows the safe order: each app starts, then its sidecar, then the
//! control plane pushes the first config (until then a sidecar answers
//! 503 `NC`, see [`crate::lifecycle`]).
//!
//! Author: Animesh Kumar Dubey

use crate::app::{inventory_app, orders_app, AppState, Fault};
use crate::config::{Applied, Cluster, Snapshot};
use crate::controlplane::{ControlPlane, PushMode};
use crate::http::{send, Request, Response, Server};
use crate::identity::{spiffe, AuthzPolicy, KeyRing};
use crate::proxy::{Clock, Sidecar, SidecarConfig};
use std::io;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex, OnceLock};

/// Options for [`Mesh::start`].
#[derive(Clone)]
pub struct MeshOptions {
    /// Address of the orders sidecar (`127.0.0.1:0` in tests).
    pub front_addr: String,
    /// Inventory replicas.
    pub replicas: usize,
    /// Clock of every sidecar.
    pub clock: Clock,
    /// The cluster policy the orders sidecar uses for inventory.
    pub inventory: Cluster,
}

impl MeshOptions {
    /// 3 replicas; inventory: 1 s deadline, 250 ms per try, 2 retries
    /// (budget 20%), eject after 3 consecutive failures for 10 s.
    pub fn new(front_addr: &str) -> Self {
        let mut c = Cluster::new("inventory", &[]);
        c.timeout_ms = 1_000;
        c.retry.per_try_timeout_ms = 250;
        c.outlier.consecutive_errors = 3;
        c.outlier.base_ejection_ms = 10_000;
        MeshOptions {
            front_addr: front_addr.to_string(),
            replicas: 3,
            clock: crate::proxy::system_clock(),
            inventory: c,
        }
    }
}

/// One inventory replica: its app and its sidecar.
pub struct Replica {
    /// `inventory-0`, ...
    pub name: String,
    /// The app's state (fault switch, counters).
    pub state: Arc<AppState>,
    /// The sidecar.
    pub sidecar: Arc<Sidecar>,
    /// The sidecar's server (stopping it takes the replica off the network).
    pub server: Option<Server>,
    _app: Server,
}

impl Replica {
    /// The sidecar's address (the endpoint other sidecars call).
    pub fn addr(&self) -> Option<SocketAddr> {
        self.server.as_ref().map(Server::local_addr)
    }

    /// The app's own address (behind the sidecar).
    pub fn app_addr(&self) -> SocketAddr {
        self._app.local_addr()
    }
}

/// The running mesh.
pub struct Mesh {
    /// The orders sidecar.
    pub orders: Arc<Sidecar>,
    /// The orders app's state.
    pub orders_state: Arc<AppState>,
    orders_server: Server,
    _orders_app: Server,
    /// Inventory replicas.
    pub inventory: Vec<Replica>,
    /// The control plane.
    pub control: Mutex<ControlPlane>,
    endpoints: Mutex<Vec<String>>,
    frontend_keys: KeyRing,
    opts: MeshOptions,
}

/// The mesh key (a demo secret; a real mesh gets keys from its CA).
pub fn demo_keys() -> KeyRing {
    KeyRing::new("k1", b"demo mesh key: never use a fixed key in production")
}

fn start_replica(i: usize, opts: &MeshOptions) -> io::Result<Replica> {
    let name = format!("inventory-{i}");
    let state = AppState::new(&name);
    let app = Server::start("127.0.0.1:0", inventory_app(state.clone()))?;
    let mut cfg = SidecarConfig::new(&name, &spiffe("shop", "inventory"), demo_keys());
    cfg.app = Some(app.local_addr());
    cfg.authz = AuthzPolicy::allow("/inventory/", &[&spiffe("shop", "orders")]);
    cfg.clock = opts.clock.clone();
    let sidecar = Arc::new(Sidecar::new(cfg));
    let server = Server::start("127.0.0.1:0", sidecar.clone().handler())?;
    Ok(Replica {
        name,
        state,
        sidecar,
        server: Some(server),
        _app: app,
    })
}

impl Mesh {
    /// Start everything and push the first config. The orders sidecar
    /// listens on `opts.front_addr`.
    pub fn start(opts: MeshOptions) -> io::Result<Mesh> {
        let inventory: Vec<Replica> = (0..opts.replicas)
            .map(|i| start_replica(i, &opts))
            .collect::<io::Result<_>>()?;
        // The orders app needs its sidecar's address and the sidecar needs
        // the app's: bind the sidecar first, then start the app.
        let orders_state = AppState::new("orders-0");
        let front_cell = Arc::new(OnceLock::new());
        let orders_app_server = Server::start(
            "127.0.0.1:0",
            orders_app(orders_state.clone(), front_cell.clone()),
        )?;
        let mut cfg = SidecarConfig::new("orders-0", &spiffe("shop", "orders"), demo_keys());
        cfg.app = Some(orders_app_server.local_addr());
        cfg.authz = AuthzPolicy::allow("/orders/", &[&spiffe("shop", "frontend")]);
        cfg.clock = opts.clock.clone();
        let orders = Arc::new(Sidecar::new(cfg));
        let orders_server = Server::start(&opts.front_addr, orders.clone().handler())?;
        let _ = front_cell.set(orders_server.local_addr());
        let endpoints: Vec<String> = inventory
            .iter()
            .filter_map(|r| r.addr().map(|a| a.to_string()))
            .collect();
        let mut control = ControlPlane::new(PushMode::Incremental);
        control.subscribe("orders-0", Some(&["inventory".to_string()]));
        for r in &inventory {
            control.subscribe(&r.name, Some(&[]));
        }
        let mesh = Mesh {
            orders,
            orders_state,
            orders_server,
            _orders_app: orders_app_server,
            inventory,
            control: Mutex::new(control),
            endpoints: Mutex::new(endpoints),
            frontend_keys: demo_keys(),
            opts,
        };
        mesh.publish_and_push();
        Ok(mesh)
    }

    /// The orders sidecar's address.
    pub fn addr(&self) -> SocketAddr {
        self.orders_server.local_addr()
    }

    /// The mesh config for the current endpoints.
    pub fn snapshot(&self) -> Snapshot {
        let eps = self
            .endpoints
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .clone();
        let mut c = self.opts.inventory.clone();
        c.endpoints = eps;
        Snapshot::new(0).with("/inventory/", c)
    }

    /// Publish the current endpoints as a new version and push it.
    pub fn publish_and_push(&self) -> Vec<(String, Applied)> {
        let snap = self.snapshot();
        self.control
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .publish(snap);
        self.push()
    }

    /// Push every sidecar what it needs over HTTP; returns the replies.
    pub fn push(&self) -> Vec<(String, Applied)> {
        let mut targets: Vec<(String, SocketAddr)> = vec![("orders-0".into(), self.addr())];
        for r in &self.inventory {
            if let Some(a) = r.addr() {
                targets.push((r.name.clone(), a));
            }
        }
        let mut out = Vec::new();
        for (pod, addr) in targets {
            loop {
                let push = self
                    .control
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .push_for(&pod);
                let Some(push) = push else { break };
                let reply = match send(addr, "POST", "/admin/config", &[], &push.text()) {
                    Ok((status, _, body)) => parse_reply(status, &body),
                    Err(e) => Applied::Nack {
                        kept: 0,
                        rejected: push.version,
                        error: e.to_string(),
                    },
                };
                self.control
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .on_reply(&pod, &reply);
                let done = !matches!(&reply, Applied::Nack { error, .. } if error.contains(crate::config::BASE_MISMATCH));
                out.push((pod.clone(), reply));
                if done {
                    break;
                }
            }
        }
        out
    }

    /// Take replica `i` out of the config (it keeps running) and push.
    pub fn remove_endpoint(&self, i: usize) -> Vec<(String, Applied)> {
        if let Some(a) = self.inventory.get(i).and_then(Replica::addr) {
            self.endpoints
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .retain(|e| *e != a.to_string());
        }
        self.publish_and_push()
    }

    /// Put replica `i` back and push.
    pub fn add_endpoint(&self, i: usize) -> Vec<(String, Applied)> {
        if let Some(a) = self.inventory.get(i).and_then(Replica::addr) {
            let mut eps = self.endpoints.lock().unwrap_or_else(|p| p.into_inner());
            if !eps.contains(&a.to_string()) {
                eps.push(a.to_string());
            }
        }
        self.publish_and_push()
    }

    /// A token for the `frontend` identity (the caller of the orders app).
    pub fn frontend_token(&self, ttl_ms: u64) -> String {
        self.frontend_keys
            .mint(&spiffe("shop", "frontend"), (self.opts.clock)(), ttl_ms)
    }

    /// Demo admin routes on the orders sidecar:
    /// `POST /admin/demo/fault?replica=1&mode=fail|hang|ok`,
    /// `POST /admin/demo/token` (a frontend token for curl; demo only),
    /// `POST /admin/demo/remove?replica=1`, `POST /admin/demo/add?replica=1`.
    pub fn install_demo_admin(self: &Arc<Self>) {
        let weak = Arc::downgrade(self);
        self.orders
            .set_admin_extension(Arc::new(move |req: &Request| {
                let Some(m) = weak.upgrade() else {
                    return Response::error(503, "mesh stopped");
                };
                if req.method != "POST" {
                    return Response::error(405, "use POST");
                }
                let replica = req.param("replica").and_then(|v| v.parse::<usize>().ok());
                match (req.path.as_str(), replica) {
                    ("/admin/demo/token", _) => {
                        Response::text(200, "text/plain", m.frontend_token(3_600_000))
                    }
                    ("/admin/demo/fault", Some(i)) if i < m.inventory.len() => {
                        let f = match req.param("mode") {
                            Some("fail") => Fault::Fail,
                            Some("hang") => Fault::Hang(2_000),
                            Some("ok") => Fault::None,
                            _ => return Response::error(400, "mode must be fail, hang or ok"),
                        };
                        m.inventory[i].state.set_fault(f);
                        Response::json(200, format!("{{\"replica\":{i},\"fault\":\"{f:?}\"}}"))
                    }
                    ("/admin/demo/remove" | "/admin/demo/add", Some(i))
                        if i < m.inventory.len() =>
                    {
                        let replies = if req.path.ends_with("remove") {
                            m.remove_endpoint(i)
                        } else {
                            m.add_endpoint(i)
                        };
                        let parts: Vec<String> = replies
                            .iter()
                            .map(|(p, r)| {
                                format!("{{\"pod\":\"{p}\",\"result\":\"{}\"}}", r.as_str())
                            })
                            .collect();
                        Response::json(
                            200,
                            format!(
                                "{{\"version\":{},\"pushes\":[{}]}}",
                                m.control.lock().unwrap_or_else(|p| p.into_inner()).latest(),
                                parts.join(",")
                            ),
                        )
                    }
                    _ => Response::error(404, "unknown demo endpoint or replica"),
                }
            }));
    }
}

/// Turn a sidecar's `/admin/config` answer back into an [`Applied`].
pub fn parse_reply(status: u16, body: &str) -> Applied {
    let num = |key: &str| -> u64 {
        body.split(&format!("\"{key}\":"))
            .nth(1)
            .map(|s| {
                s.chars()
                    .take_while(|c| c.is_ascii_digit())
                    .collect::<String>()
            })
            .and_then(|s| s.parse().ok())
            .unwrap_or(0)
    };
    match status {
        200 => Applied::Ack(num("ack")),
        409 => Applied::Stale {
            kept: num("kept"),
            offered: num("stale"),
        },
        _ => Applied::Nack {
            kept: num("kept"),
            rejected: num("nack"),
            error: body.to_string(),
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn replies_parse_back() {
        assert_eq!(parse_reply(200, "{\"ack\":12}"), Applied::Ack(12));
        assert_eq!(
            parse_reply(409, "{\"stale\":3,\"kept\":5}"),
            Applied::Stale {
                kept: 5,
                offered: 3
            }
        );
        match parse_reply(400, "{\"nack\":7,\"kept\":6,\"error\":\"x\"}") {
            Applied::Nack {
                kept: 6,
                rejected: 7,
                ..
            } => {}
            other => panic!("{other:?}"),
        }
    }
}
