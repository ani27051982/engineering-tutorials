//! The demo applications behind the sidecars: `orders` and `inventory`.
//!
//! They know nothing about the mesh: no keys, no retries, no endpoints, no
//! metrics. `orders` calls `inventory` at its own sidecar's
//! `/outbound/inventory/...` and copies the incoming `traceparent` to that
//! call (the one mesh duty an app keeps). `inventory` reads who called it
//! from the `x-mesh-peer` header its sidecar sets.
//!
//! Each app has a fault switch ([`Fault`]) so tests and the demo can make
//! one replica fail or hang.
//!
//! Author: Animesh Kumar Dubey

use crate::http::{json_string, send_with_deadline, Handler, Request, Response};
use crate::identity::PEER_HEADER;
use crate::metrics::Counter;
use crate::trace::{TraceContext, TRACEPARENT};
use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

/// How a replica behaves.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Fault {
    /// Answers normally.
    None,
    /// Answers 503 at once.
    Fail,
    /// Sleeps this long before answering (a slow or hung replica).
    Hang(u64),
}

/// A replica's state, shared with tests.
#[derive(Debug)]
pub struct AppState {
    /// Replica name.
    pub name: String,
    fault: Mutex<Fault>,
    /// Requests served.
    pub requests: Counter,
    /// Requests in progress.
    pub active: AtomicI64,
    /// The last `x-mesh-peer` seen.
    pub last_peer: Mutex<Option<String>>,
    /// The last `traceparent` seen.
    pub last_traceparent: Mutex<Option<String>>,
    /// Copy `traceparent` to outbound calls (orders only).
    pub propagate_trace: AtomicBool,
}

impl AppState {
    /// A healthy replica.
    pub fn new(name: &str) -> Arc<Self> {
        Arc::new(AppState {
            name: name.to_string(),
            fault: Mutex::new(Fault::None),
            requests: Counter::default(),
            active: AtomicI64::new(0),
            last_peer: Mutex::new(None),
            last_traceparent: Mutex::new(None),
            propagate_trace: AtomicBool::new(true),
        })
    }

    /// Set the fault.
    pub fn set_fault(&self, f: Fault) {
        *self.fault.lock().unwrap_or_else(|p| p.into_inner()) = f;
    }

    /// The fault.
    pub fn fault(&self) -> Fault {
        *self.fault.lock().unwrap_or_else(|p| p.into_inner())
    }

    fn enter(&self, req: &Request) -> Option<Response> {
        self.requests.inc();
        *self.last_peer.lock().unwrap_or_else(|p| p.into_inner()) =
            req.header(PEER_HEADER).map(str::to_string);
        *self
            .last_traceparent
            .lock()
            .unwrap_or_else(|p| p.into_inner()) = req.header(TRACEPARENT).map(str::to_string);
        match self.fault() {
            Fault::None => None,
            Fault::Fail => Some(Response::error(503, &format!("{} is failing", self.name))),
            Fault::Hang(ms) => {
                std::thread::sleep(Duration::from_millis(ms));
                None
            }
        }
    }
}

fn trace_id(req: &Request) -> String {
    req.header(TRACEPARENT)
        .and_then(TraceContext::parse)
        .map(|t| t.trace_hex())
        .unwrap_or_default()
}

/// `GET /inventory/items/{id}` -> `{"item":42,"stock":94,"replica":...}`.
pub fn inventory_app(state: Arc<AppState>) -> Handler {
    Arc::new(move |req: &Request| {
        state.active.fetch_add(1, Ordering::SeqCst);
        let resp = (|| {
            if let Some(r) = state.enter(req) {
                return r;
            }
            let Some(id) = req
                .path
                .strip_prefix("/inventory/items/")
                .and_then(|s| s.parse::<u64>().ok())
            else {
                return Response::error(404, "no such item");
            };
            Response::json(
                200,
                format!(
                    "{{\"item\":{id},\"stock\":{},\"replica\":{},\"peer\":{},\"trace_id\":{}}}",
                    (id * 7) % 100,
                    json_string(&state.name),
                    json_string(req.header(PEER_HEADER).unwrap_or("")),
                    json_string(&trace_id(req))
                ),
            )
        })();
        state.active.fetch_sub(1, Ordering::SeqCst);
        resp
    })
}

/// `GET /orders/{id}`: calls inventory through `sidecar`'s outbound path
/// and answers `{"order":7,"trace_id":...,"inventory":{...}}`, or 502 if
/// inventory could not be reached. `sidecar` is filled in once the sidecar
/// is listening (the app starts first, as in a pod, and must not need the
/// sidecar to start).
pub fn orders_app(state: Arc<AppState>, sidecar: Arc<OnceLock<SocketAddr>>) -> Handler {
    Arc::new(move |req: &Request| {
        state.active.fetch_add(1, Ordering::SeqCst);
        let resp = (|| {
            if let Some(r) = state.enter(req) {
                return r;
            }
            let Some(id) = req
                .path
                .strip_prefix("/orders/")
                .and_then(|s| s.parse::<u64>().ok())
            else {
                return Response::error(404, "no such order");
            };
            let mut headers = Vec::new();
            let tp = req.header(TRACEPARENT).unwrap_or("").to_string();
            if state.propagate_trace.load(Ordering::Relaxed) && !tp.is_empty() {
                headers.push((TRACEPARENT, tp.as_str()));
            }
            let target = format!("/outbound/inventory/items/{id}");
            let Some(&sidecar) = sidecar.get() else {
                return Response::error(502, "no local sidecar yet");
            };
            match send_with_deadline(
                sidecar,
                "GET",
                &target,
                &headers,
                "",
                Duration::from_secs(5),
            ) {
                Ok((200, _, body)) => Response::json(
                    200,
                    format!(
                        "{{\"order\":{id},\"trace_id\":{},\"inventory\":{body}}}",
                        json_string(&trace_id(req))
                    ),
                ),
                Ok((status, _, _)) => Response::json(
                    502,
                    format!("{{\"error\":\"inventory unavailable\",\"status\":{status}}}"),
                ),
                Err(e) => Response::json(
                    502,
                    format!(
                        "{{\"error\":\"inventory unreachable\",\"cause\":\"{}\"}}",
                        e.as_str()
                    ),
                ),
            }
        })();
        state.active.fetch_sub(1, Ordering::SeqCst);
        resp
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn get(path: &str) -> Request {
        Request {
            method: "GET".into(),
            raw_target: path.into(),
            path: path.into(),
            query: Vec::new(),
            headers: vec![(
                PEER_HEADER.into(),
                "spiffe://mesh.local/ns/shop/sa/orders".into(),
            )],
            body: Vec::new(),
        }
    }

    #[test]
    fn inventory_answers_and_can_be_made_to_fail() {
        let st = AppState::new("inventory-0");
        let h = inventory_app(st.clone());
        let r = h(&get("/inventory/items/42"));
        assert_eq!(r.status, 200);
        assert!(r.body.starts_with("{\"item\":42,\"stock\":94,\"replica\":\"inventory-0\",\"peer\":\"spiffe://mesh.local/ns/shop/sa/orders\""), "{}", r.body);
        assert_eq!(h(&get("/inventory/nope")).status, 404);
        st.set_fault(Fault::Fail);
        assert_eq!(h(&get("/inventory/items/1")).status, 503);
        assert_eq!(
            (st.requests.get(), st.active.load(Ordering::SeqCst)),
            (3, 0)
        );
        assert_eq!(
            st.last_peer.lock().unwrap().as_deref(),
            Some("spiffe://mesh.local/ns/shop/sa/orders")
        );
    }

    #[test]
    fn orders_reports_an_unreachable_sidecar() {
        let free = std::net::TcpListener::bind("127.0.0.1:0")
            .unwrap()
            .local_addr()
            .unwrap();
        let cell = Arc::new(OnceLock::new());
        let h = orders_app(AppState::new("orders-0"), cell.clone());
        assert_eq!(h(&get("/orders/1")).status, 502);
        cell.set(free).unwrap();
        let r = h(&get("/orders/1"));
        assert_eq!(r.status, 502);
        assert!(r.body.contains("connect_failure"), "{}", r.body);
        assert_eq!(h(&get("/orders/x")).status, 404);
    }
}
