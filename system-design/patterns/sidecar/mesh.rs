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
//! Everything here runs on one machine, so every caller of a sidecar comes
//! from loopback and none is refused on `/outbound` or `/admin`. In a real
//! deployment a control plane on another machine could not POST to
//! `/admin/config` either: the sidecar connects out to it and receives its
//! config on that connection (xDS).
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
use std::time::Duration;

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
    /// How long the orders sidecar still accepts inbound requests after a
    /// drain starts.
    pub inbound_grace_ms: u64,
    /// Seed of trace ids, jitter and round-robin starts (`None`: a new one
    /// for every sidecar and every start, as in production).
    pub seed: Option<u64>,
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
            inbound_grace_ms: 0,
            seed: None,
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
    pushing: Mutex<()>,
    frontend_keys: KeyRing,
    opts: MeshOptions,
}

/// The mesh key (a demo secret; a real mesh gets keys from its CA).
pub fn demo_keys() -> KeyRing {
    KeyRing::new("k1", b"demo mesh key: never use a fixed key in production")
}

fn sidecar_config(name: &str, service: &str, opts: &MeshOptions) -> SidecarConfig {
    let mut cfg = SidecarConfig::new(name, &spiffe("shop", service), demo_keys());
    cfg.clock = opts.clock.clone();
    if let Some(s) = opts.seed {
        cfg.seed = s ^ crate::rng::hash_str(name);
    }
    cfg
}

fn start_replica(i: usize, opts: &MeshOptions) -> io::Result<Replica> {
    let name = format!("inventory-{i}");
    let state = AppState::new(&name);
    let app = Server::start("127.0.0.1:0", inventory_app(state.clone()))?;
    let mut cfg = sidecar_config(&name, "inventory", opts);
    cfg.app = Some(app.local_addr());
    cfg.authz = AuthzPolicy::allow("/inventory/", &[&spiffe("shop", "orders")]);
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
        let mut cfg = sidecar_config("orders-0", "orders", &opts);
        cfg.app = Some(orders_app_server.local_addr());
        cfg.authz = AuthzPolicy::allow("/orders/", &[&spiffe("shop", "frontend")]);
        cfg.inbound_grace_ms = opts.inbound_grace_ms;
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
            pushing: Mutex::new(()),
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

    /// After the drain: wait (at most `max`) until the orders sidecar has
    /// written its last answers.
    pub fn wait_idle(&self, max: Duration) -> bool {
        self.orders_server.wait_idle(max)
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

    /// Push every sidecar what it needs over HTTP; returns the replies. A
    /// push that got no answer ([`Applied::Lost`]) is sent again by the next
    /// call, so call this now and then (the demo program does, every 2 s);
    /// it sends nothing when every sidecar is up to date.
    pub fn push(&self) -> Vec<(String, Applied)> {
        let _one_at_a_time = self.pushing.lock().unwrap_or_else(|p| p.into_inner());
        let mut targets: Vec<(String, SocketAddr)> = vec![("orders-0".into(), self.addr())];
        for r in &self.inventory {
            if let Some(a) = r.addr() {
                targets.push((r.name.clone(), a));
            }
        }
        let mut out = Vec::new();
        for (pod, addr) in targets {
            // A second push answers a delta on the wrong base or a stale
            // version; more than a few means something is broken: next time.
            for _ in 0..4 {
                let push = self
                    .control
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .push_for(&pod);
                let Some(push) = push else { break };
                let reply = match send(addr, "POST", "/admin/config", &[], &push.text()) {
                    Ok((status, _, body)) => parse_reply(status, &body),
                    Err(_) => None,
                }
                .unwrap_or(Applied::Lost {
                    version: push.version,
                });
                self.control
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .on_reply(&pod, &reply);
                let lost = matches!(reply, Applied::Lost { .. });
                out.push((pod.clone(), reply));
                if lost {
                    break;
                }
            }
        }
        out
    }

    /// Take replica `i` out of the config and push. It keeps running and
    /// serving: a caller that has not applied the push yet may still send to
    /// it. A real removal drains the replica after this.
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

/// Turn a sidecar's `/admin/config` answer back into an [`Applied`]; `None`
/// if it is not an answer to the push (a `503` over the connection limit).
pub fn parse_reply(status: u16, body: &str) -> Option<Applied> {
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
    // The NACK's reason, which starts with BASE_MISMATCH for a wrong base.
    let error = body.split("\"error\":\"").nth(1).unwrap_or(body);
    match status {
        200 => Some(Applied::Ack(num("ack"))),
        409 => Some(Applied::Stale {
            kept: num("kept"),
            offered: num("stale"),
        }),
        400 => Some(Applied::Nack {
            kept: num("kept"),
            rejected: num("nack"),
            error: error.trim_end_matches("\"}").to_string(),
        }),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::http::Handler;

    #[test]
    fn a_push_that_gets_no_answer_is_sent_again() {
        let mut mesh = Mesh::start(MeshOptions::new("127.0.0.1:0")).unwrap();
        // The orders sidecar cannot answer for a while.
        let busy: Handler = Arc::new(|_: &Request| Response::error(503, "too many connections"));
        mesh.orders_server = Server::start("127.0.0.1:0", busy).unwrap();
        let r = mesh.remove_endpoint(0);
        assert_eq!(r[0], ("orders-0".into(), Applied::Lost { version: 2 }));
        assert_eq!((r.len(), mesh.orders.version()), (1, 1));
        mesh.orders_server = Server::start("127.0.0.1:0", mesh.orders.clone().handler()).unwrap();
        assert_eq!(mesh.push(), vec![("orders-0".into(), Applied::Ack(2))]);
        assert!(mesh.push().is_empty(), "nothing left to send");
        assert!(mesh.wait_idle(Duration::from_secs(10)));
    }

    #[test]
    fn replies_parse_back() {
        assert_eq!(parse_reply(200, "{\"ack\":12}"), Some(Applied::Ack(12)));
        assert_eq!(parse_reply(503, "{\"error\":\"x\"}"), None);
        assert_eq!(
            parse_reply(409, "{\"stale\":3,\"kept\":5}"),
            Some(Applied::Stale {
                kept: 5,
                offered: 3
            })
        );
        match parse_reply(400, "{\"nack\":7,\"kept\":6,\"error\":\"x\"}") {
            Some(Applied::Nack {
                kept: 6,
                rejected: 7,
                error,
            }) => assert_eq!(error, "x"),
            other => panic!("{other:?}"),
        }
    }
}
