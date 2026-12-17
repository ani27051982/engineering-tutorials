//! The HTTP front end: a simulated cluster behind a small JSON API.
//!
//! | Method and path | Does |
//! |---|---|
//! | `GET /kv/<key>` | read: `{"key", "values", "context", "answered_by", "repaired"}`; 404 if no live value |
//! | `PUT /kv/<key>` | write the body as the value; send the last read's context in `X-Context` |
//! | `DELETE /kv/<key>` | write a tombstone (also takes `X-Context`) |
//! | `GET /ring/<key>` | the key's ring position and preference list |
//! | `GET /nodes` | every node: up or down, keys held, hints held; plus N, R, W |
//! | `POST /admin/fail/<node>`, `/admin/recover/<node>`, `/admin/wipe/<node>` | failure injection |
//! | `POST /admin/handoff` | deliver hints to recovered replicas |
//! | `POST /admin/anti-entropy` | one Merkle-tree sweep over every pair of up nodes |
//! | `POST /admin/quorum?r=R&w=W` | change R and W |
//!
//! `PUT` and `DELETE` also take `?coordinator=<node>` to pick which replica
//! coordinates (that is how the tests make two clients write concurrently).
//! The context is the vector clock's text form, `a:2,b:1`; reads return it
//! both in the body and in an `X-Context` header, so a `curl` user can copy
//! it into the next write.
//!
//! Status codes: `400` bad context, empty key or a coordinator that is not
//! a replica; `404` unknown node or endpoint, or a key with no live value;
//! `405` wrong method; `503` quorum not met or the chosen node is down.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{Cluster, KvError, ReadReport, WriteReport};
use crate::http::{json_string, Handler, Request, Response};
use crate::ring::Ring;
use crate::vclock::VClock;
use std::sync::{Arc, Mutex, MutexGuard};

/// A cluster shared by the server's connection threads.
pub struct KvService {
    cluster: Mutex<Cluster>,
}

fn list(items: &[String]) -> String {
    format!(
        "[{}]",
        items
            .iter()
            .map(|s| json_string(s))
            .collect::<Vec<_>>()
            .join(",")
    )
}

fn error_response(e: &KvError) -> Response {
    match e {
        KvError::Quorum { needed, got, .. } => Response::json(
            503,
            format!(
                "{{\"error\":{},\"needed\":{needed},\"got\":{got}}}",
                json_string(&e.to_string())
            ),
        )
        .with_header("Retry-After", "1"),
        KvError::NodeDown(_) => {
            Response::error(503, &e.to_string()).with_header("Retry-After", "1")
        }
        KvError::UnknownNode(_) => Response::error(404, &e.to_string()),
        KvError::NotAReplica { .. } | KvError::EmptyKey | KvError::InvalidConfig(_) => {
            Response::error(400, &e.to_string())
        }
    }
}

impl KvService {
    /// Serve `cluster`.
    pub fn new(cluster: Cluster) -> Self {
        KvService {
            cluster: Mutex::new(cluster),
        }
    }

    /// The cluster, for tests that want to look inside or inject failures
    /// directly.
    pub fn cluster(&self) -> MutexGuard<'_, Cluster> {
        // Every cluster operation either completes or returns before
        // changing anything visible, so a poisoned lock is safe to reuse.
        self.cluster.lock().unwrap_or_else(|p| p.into_inner())
    }

    /// This service as an HTTP handler for [`crate::http::Server`].
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| self.handle(req))
    }

    /// Route one request (no sockets needed, so it is unit-testable).
    pub fn handle(&self, req: &Request) -> Response {
        let path = req.path.as_str();
        if let Some(key) = path.strip_prefix("/kv/") {
            return match req.method.as_str() {
                "GET" => self.read(key),
                "PUT" => self.write(
                    req,
                    key,
                    Some(String::from_utf8_lossy(&req.body).into_owned()),
                ),
                "DELETE" => self.write(req, key, None),
                _ => Response::error(405, "use GET, PUT or DELETE")
                    .with_header("Allow", "GET, PUT, DELETE"),
            };
        }
        if let Some(key) = path.strip_prefix("/ring/") {
            if req.method != "GET" {
                return Response::error(405, "use GET").with_header("Allow", "GET");
            }
            let prefs = self.cluster().preference_list(key);
            return Response::json(
                200,
                format!(
                    "{{\"key\":{},\"point\":\"{}\",\"preference_list\":{}}}",
                    json_string(key),
                    Ring::key_point(key),
                    list(&prefs)
                ),
            );
        }
        if path == "/nodes" {
            if req.method != "GET" {
                return Response::error(405, "use GET").with_header("Allow", "GET");
            }
            return self.nodes();
        }
        if let Some(action) = path.strip_prefix("/admin/") {
            if req.method != "POST" {
                return Response::error(405, "use POST").with_header("Allow", "POST");
            }
            return self.admin(req, action);
        }
        Response::error(404, "no such endpoint")
    }

    fn read(&self, key: &str) -> Response {
        let report: ReadReport = match self.cluster().get(key) {
            Ok(r) => r,
            Err(e) => return error_response(&e),
        };
        let values: Vec<String> = report
            .versions
            .iter()
            .map(|v| {
                v.value
                    .as_deref()
                    .map_or_else(|| "null".to_string(), json_string)
            })
            .collect();
        let ctx = report.context.to_string();
        let status = if report.found() { 200 } else { 404 };
        Response::json(
            status,
            format!(
                "{{\"key\":{},\"values\":[{}],\"context\":{},\"answered_by\":{},\"repaired\":{}}}",
                json_string(key),
                values.join(","),
                json_string(&ctx),
                list(&report.answered_by),
                list(&report.repaired)
            ),
        )
        .with_header("X-Context", &ctx)
    }

    fn write(&self, req: &Request, key: &str, value: Option<String>) -> Response {
        let context = match VClock::parse(req.header("x-context").unwrap_or("")) {
            Ok(c) => c,
            Err(e) => return Response::error(400, &e.to_string()),
        };
        let mut cluster = self.cluster();
        let result = match (req.param("coordinator"), value.as_deref()) {
            (Some(c), Some(v)) => cluster.put_via(c, key, v, &context),
            (None, Some(v)) => cluster.put(key, v, &context),
            (_, None) => cluster.delete(key, &context),
        };
        drop(cluster);
        let report: WriteReport = match result {
            Ok(r) => r,
            Err(e) => return error_response(&e),
        };
        let hinted: Vec<String> = report
            .hinted
            .iter()
            .map(|(holder, to)| {
                format!(
                    "{{\"holder\":{},\"for\":{}}}",
                    json_string(holder),
                    json_string(to)
                )
            })
            .collect();
        let ctx = report.clock.to_string();
        Response::json(
            200,
            format!(
                "{{\"key\":{},\"context\":{},\"coordinator\":{},\"acks\":{},\"written\":{},\"hinted\":[{}]}}",
                json_string(key),
                json_string(&ctx),
                json_string(&report.coordinator),
                report.acks,
                list(&report.written),
                hinted.join(",")
            ),
        )
        .with_header("X-Context", &ctx)
    }

    fn nodes(&self) -> Response {
        let cluster = self.cluster();
        let nodes: Vec<String> = cluster
            .nodes()
            .map(|n| {
                format!(
                    "{{\"name\":{},\"up\":{},\"keys\":{},\"hints\":{}}}",
                    json_string(n.name()),
                    n.is_up(),
                    n.len(),
                    n.hints().len()
                )
            })
            .collect();
        let c = cluster.config();
        Response::json(
            200,
            format!(
                "{{\"n\":{},\"r\":{},\"w\":{},\"nodes\":[{}]}}",
                c.n,
                c.r,
                c.w,
                nodes.join(",")
            ),
        )
    }

    fn admin(&self, req: &Request, action: &str) -> Response {
        let mut cluster = self.cluster();
        let node_op = |cluster: &mut Cluster, name: &str, op: &str| -> Result<(), KvError> {
            match op {
                "fail" => cluster.fail(name),
                "recover" => cluster.recover(name),
                _ => cluster.wipe(name),
            }
        };
        match action.split_once('/') {
            Some((op @ ("fail" | "recover" | "wipe"), name)) => {
                match node_op(&mut cluster, name, op) {
                    Ok(()) => {
                        let up = cluster.node(name).is_some_and(|n| n.is_up());
                        Response::json(
                            200,
                            format!("{{\"node\":{},\"up\":{up}}}", json_string(name)),
                        )
                    }
                    Err(e) => error_response(&e),
                }
            }
            None if action == "handoff" => {
                let d: Vec<String> = cluster
                    .handoff()
                    .iter()
                    .map(|d| {
                        format!(
                            "{{\"from\":{},\"to\":{},\"key\":{}}}",
                            json_string(&d.from),
                            json_string(&d.to),
                            json_string(&d.key)
                        )
                    })
                    .collect();
                Response::json(200, format!("{{\"delivered\":[{}]}}", d.join(",")))
            }
            None if action == "anti-entropy" => {
                let x: Vec<String> = cluster
                    .anti_entropy_all()
                    .iter()
                    .map(|r| {
                        format!(
                            "{{\"a\":{},\"b\":{},\"shared_keys\":{},\"hashes_compared\":{},\"differing_leaves\":{},\"repaired_keys\":{}}}",
                            json_string(&r.a),
                            json_string(&r.b),
                            r.shared_keys,
                            r.hashes_compared,
                            r.differing_leaves,
                            list(&r.repaired_keys)
                        )
                    })
                    .collect();
                Response::json(200, format!("{{\"exchanges\":[{}]}}", x.join(",")))
            }
            None if action == "quorum" => {
                let parse = |name: &str, current: usize| match req.param(name) {
                    None => Some(current),
                    Some(v) => v.parse().ok(),
                };
                let (r, w) = (
                    parse("r", cluster.config().r),
                    parse("w", cluster.config().w),
                );
                let (Some(r), Some(w)) = (r, w) else {
                    return Response::error(400, "r and w must be integers");
                };
                match cluster.set_quorum(r, w) {
                    Ok(()) => Response::json(
                        200,
                        format!("{{\"n\":{},\"r\":{r},\"w\":{w}}}", cluster.config().n),
                    ),
                    Err(e) => error_response(&e),
                }
            }
            _ => Response::error(404, "no such admin action"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cluster::Config;

    fn req(method: &str, target: &str, headers: &[(&str, &str)], body: &str) -> Request {
        let (path, query) = target.split_once('?').unwrap_or((target, ""));
        Request {
            method: method.into(),
            path: path.into(),
            query: query
                .split('&')
                .filter(|p| !p.is_empty())
                .map(|p| {
                    let (k, v) = p.split_once('=').unwrap_or((p, ""));
                    (k.to_string(), v.to_string())
                })
                .collect(),
            headers: headers
                .iter()
                .map(|(k, v)| (k.to_ascii_lowercase(), v.to_string()))
                .collect(),
            body: body.as_bytes().to_vec(),
        }
    }

    fn service() -> KvService {
        KvService::new(Cluster::new(Config::default(), &["a", "b", "c", "d", "e"]).unwrap())
    }

    fn ctx_of(r: &Response) -> String {
        r.headers
            .iter()
            .find(|(k, _)| k == "X-Context")
            .map(|(_, v)| v.clone())
            .unwrap()
    }

    #[test]
    fn put_then_get_then_update_with_context() {
        let s = service();
        let put = s.handle(&req("PUT", "/kv/user:1", &[], "Ada"));
        assert_eq!(put.status, 200, "{}", put.body);
        let get = s.handle(&req("GET", "/kv/user:1", &[], ""));
        assert_eq!(get.status, 200);
        assert!(get.body.contains("\"values\":[\"Ada\"]"), "{}", get.body);
        let ctx = ctx_of(&get);
        assert_eq!(ctx, ctx_of(&put));
        let upd = s.handle(&req("PUT", "/kv/user:1", &[("X-Context", &ctx)], "Ada L."));
        assert_eq!(upd.status, 200);
        assert!(s
            .handle(&req("GET", "/kv/user:1", &[], ""))
            .body
            .contains("[\"Ada L.\"]"));
    }

    #[test]
    fn delete_makes_the_key_404_but_keeps_a_context() {
        let s = service();
        let ctx = ctx_of(&s.handle(&req("PUT", "/kv/k", &[], "v")));
        assert_eq!(
            s.handle(&req("DELETE", "/kv/k", &[("X-Context", &ctx)], ""))
                .status,
            200
        );
        let g = s.handle(&req("GET", "/kv/k", &[], ""));
        assert_eq!(g.status, 404);
        assert!(g.body.contains("\"values\":[null]"), "{}", g.body);
        assert_eq!(s.handle(&req("GET", "/kv/never", &[], "")).status, 404);
    }

    #[test]
    fn errors_map_to_status_codes() {
        let s = service();
        assert_eq!(
            s.handle(&req("PUT", "/kv/k", &[("X-Context", "a:x")], "v"))
                .status,
            400
        );
        assert_eq!(s.handle(&req("PUT", "/kv/", &[], "v")).status, 400);
        assert_eq!(s.handle(&req("POST", "/kv/k", &[], "v")).status, 405);
        assert_eq!(s.handle(&req("GET", "/admin/handoff", &[], "")).status, 405);
        assert_eq!(s.handle(&req("POST", "/nodes", &[], "")).status, 405);
        assert_eq!(s.handle(&req("POST", "/ring/k", &[], "")).status, 405);
        assert_eq!(s.handle(&req("GET", "/nope", &[], "")).status, 404);
        assert_eq!(
            s.handle(&req("POST", "/admin/fail/zz", &[], "")).status,
            404
        );
        assert_eq!(s.handle(&req("POST", "/admin/reboot", &[], "")).status, 404);
        assert_eq!(
            s.handle(&req("POST", "/admin/quorum?r=9", &[], "")).status,
            400
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/quorum?r=x", &[], "")).status,
            400
        );
        let prefs = s.cluster().preference_list("k");
        let outsider = ["a", "b", "c", "d", "e"]
            .into_iter()
            .find(|n| !prefs.contains(&n.to_string()))
            .unwrap();
        assert_eq!(
            s.handle(&req(
                "PUT",
                &format!("/kv/k?coordinator={outsider}"),
                &[],
                "v"
            ))
            .status,
            400
        );
        for p in &prefs {
            assert_eq!(
                s.handle(&req("POST", &format!("/admin/fail/{p}"), &[], ""))
                    .status,
                200
            );
        }
        let r = s.handle(&req("GET", "/kv/k", &[], ""));
        assert_eq!(r.status, 503);
        assert!(r.body.contains("\"needed\":2,\"got\":0"), "{}", r.body);
        assert_eq!(
            s.handle(&req(
                "PUT",
                &format!("/kv/k?coordinator={}", prefs[0]),
                &[],
                "v"
            ))
            .status,
            503
        );
    }

    #[test]
    fn ring_nodes_and_admin_endpoints() {
        let s = service();
        let ring = s.handle(&req("GET", "/ring/user:1", &[], ""));
        assert!(ring
            .body
            .contains(&format!("\"point\":\"{}\"", Ring::key_point("user:1"))));
        s.handle(&req("PUT", "/kv/x", &[], "1"));
        let nodes = s.handle(&req("GET", "/nodes", &[], ""));
        assert!(
            nodes.body.starts_with("{\"n\":3,\"r\":2,\"w\":2,"),
            "{}",
            nodes.body
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/quorum?r=1&w=3", &[], ""))
                .body,
            "{\"n\":3,\"r\":1,\"w\":3}"
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/wipe/a", &[], "")).body,
            "{\"node\":\"a\",\"up\":true}"
        );
        assert!(s
            .handle(&req("POST", "/admin/anti-entropy", &[], ""))
            .body
            .starts_with("{\"exchanges\":["));
        assert_eq!(
            s.handle(&req("POST", "/admin/handoff", &[], "")).body,
            "{\"delivered\":[]}"
        );
    }
}
