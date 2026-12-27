//! # Sidecar
//!
//! Cross-cutting concerns live in a proxy deployed next to the application,
//! not in it. The application handler knows only its business; a
//! [`Sidecar`] receives every request first and adds what every service
//! needs:
//!
//! 1. a request id (the caller's `x-request-id`, matched case-insensitively,
//!    if it is valid, or the next generated `req-1`, `req-2`, ...);
//! 2. `authorization: Bearer <token>` from its [`SidecarConfig`], replacing
//!    whatever the caller sent (the platform owns the credential);
//! 3. one retry of a `GET` whose answer was a failure (status >= 500), with
//!    no pause; other methods are never retried;
//! 4. per-route metrics (`"<METHOD> <path>"`: requests and final 5xx) and a
//!    log line per request.
//!
//! [`Sidecar::reconfigure`] changes those concerns while the very same app
//! keeps serving. In Kubernetes the sidecar is a second container in the pod
//! (Envoy, the Linkerd proxy); here it is a value wrapping a closure.
//! Behaviour matches `designpatterns/fixtures/regression/sidecar.json`.
//!
//! Rust handlers return a [`Response`] and cannot throw, so the "app crashed"
//! case of the other languages does not exist here: a failing app answers 5xx.
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

use crate::microservices::apigateway::{Request, Response, ServiceHandler, REQUEST_ID_HEADER};
use crate::microservices::correlationid::is_valid_correlation_id;

/// Header carrying the platform credential (lower case, like every header here).
pub const AUTHORIZATION_HEADER: &str = "authorization";

/// What the platform controls, separately from the app.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SidecarConfig {
    /// Sent as `authorization: Bearer <token>`; empty sends none.
    pub auth_token: String,
    /// Retry a failed `GET` exactly once.
    pub retry_idempotent: bool,
}

impl SidecarConfig {
    /// A configuration with the given token and retry switch.
    pub fn new(auth_token: &str, retry_idempotent: bool) -> Self {
        SidecarConfig {
            auth_token: auth_token.to_string(),
            retry_idempotent,
        }
    }
}

impl Default for SidecarConfig {
    /// No token, `GET` retries on.
    fn default() -> Self {
        SidecarConfig::new("", true)
    }
}

/// Requests and final 5xx answers for one `"<METHOD> <path>"`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RouteMetrics {
    /// `"<METHOD> <path>"`.
    pub route: String,
    /// Requests, however many attempts each took.
    pub count: u64,
    /// Requests whose final status was >= 500.
    pub errors: u64,
}

/// Writes spaces, control characters and the Unicode line separators as `%XX`.
/// The caller chooses the path; written raw, `"/x\nreq-9 GET /admin -> 200"`
/// would add a line to the log that no request ever made.
fn log_safe(text: &str) -> String {
    let mut safe = String::new();
    for c in text.chars() {
        if c == ' ' || c.is_control() || matches!(c, '\u{2028}' | '\u{2029}') {
            for byte in c.to_string().bytes() {
                safe.push_str(&format!("%{byte:02X}"));
            }
        } else {
            safe.push(c);
        }
    }
    safe
}

/// A proxy that adds auth, request ids, one GET retry and metrics to an app.
///
/// ```
/// use designpatterns::microservices::apigateway::{Request, Response};
/// use designpatterns::microservices::sidecar::{Sidecar, SidecarConfig};
///
/// let app = |req: &Request| Response::new(200, req.header("authorization").unwrap_or("none"));
/// let mut sidecar = Sidecar::new(app, SidecarConfig::new("s3cret", true));
/// let res = sidecar.handle(&Request::new("GET", "/orders"));
/// assert_eq!(res.body, "Bearer s3cret");
/// assert_eq!(res.header("x-request-id"), Some("req-1"));
///
/// sidecar.reconfigure(SidecarConfig::new("rotated", false)); // same app, new token
/// assert_eq!(sidecar.handle(&Request::new("GET", "/orders")).body, "Bearer rotated");
/// assert_eq!(sidecar.metrics()[0].count, 2);
/// ```
pub struct Sidecar {
    app: ServiceHandler,
    config: SidecarConfig,
    next_id: Box<dyn FnMut() -> String>,
    // BTreeMap keeps metrics() sorted by route for free.
    metrics: BTreeMap<String, (u64, u64)>,
    log: Vec<String>,
}

impl fmt::Debug for Sidecar {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Sidecar")
            .field("config", &self.config)
            .field("metrics", &self.metrics)
            .field("log", &self.log)
            .finish_non_exhaustive()
    }
}

/// Copy of `headers` without `name`, compared case-insensitively, so that
/// inserting the canonical lower-case name afterwards never leaves two copies.
fn without(headers: &BTreeMap<String, String>, name: &str) -> BTreeMap<String, String> {
    headers
        .iter()
        .filter(|(k, _)| !k.eq_ignore_ascii_case(name))
        .map(|(k, v)| (k.clone(), v.clone()))
        .collect()
}

/// Case-insensitive header lookup over a map whose keys may not be lower case.
fn lookup<'a>(headers: &'a BTreeMap<String, String>, name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(k, _)| k.eq_ignore_ascii_case(name))
        .map(|(_, v)| v.as_str())
}

impl Sidecar {
    /// Wraps `app`; ids for requests without one are `req-1`, `req-2`, ...
    pub fn new(app: impl FnMut(&Request) -> Response + 'static, config: SidecarConfig) -> Self {
        let mut n = 0u64;
        Self::with_id_generator(app, config, move || {
            n += 1;
            format!("req-{n}")
        })
    }

    /// Like [`Sidecar::new`] with an injected request-id generator.
    pub fn with_id_generator(
        app: impl FnMut(&Request) -> Response + 'static,
        config: SidecarConfig,
        next_id: impl FnMut() -> String + 'static,
    ) -> Self {
        Sidecar {
            app: Box::new(app),
            config,
            next_id: Box::new(next_id),
            metrics: BTreeMap::new(),
            log: Vec::new(),
        }
    }

    /// The configuration in force.
    pub fn config(&self) -> &SidecarConfig {
        &self.config
    }

    /// Replaces the configuration for later requests; the app is untouched.
    pub fn reconfigure(&mut self, config: SidecarConfig) {
        self.config = config;
    }

    /// Forwards `request` to the app with the configured concerns.
    pub fn handle(&mut self, request: &Request) -> Response {
        let id = match lookup(&request.headers, REQUEST_ID_HEADER) {
            Some(existing) if is_valid_correlation_id(existing) => existing.to_string(),
            _ => (self.next_id)(),
        };
        let mut forwarded = request.clone();
        forwarded.headers = without(&request.headers, REQUEST_ID_HEADER);
        forwarded
            .headers
            .insert(REQUEST_ID_HEADER.to_string(), id.clone());
        if !self.config.auth_token.is_empty() {
            // The platform owns the credential, so it replaces whatever the caller sent.
            forwarded.headers = without(&forwarded.headers, AUTHORIZATION_HEADER);
            forwarded.headers.insert(
                AUTHORIZATION_HEADER.to_string(),
                format!("Bearer {}", self.config.auth_token),
            );
        }

        // Only GET is retried: retrying a POST that failed after the app acted
        // would do it twice.
        let max_attempts = if self.config.retry_idempotent && request.method == "GET" {
            2
        } else {
            1
        };
        let mut attempts = 0;
        let mut response = loop {
            attempts += 1;
            let response = (self.app)(&forwarded);
            if response.status < 500 || attempts >= max_attempts {
                break response;
            }
        };

        let route = format!("{} {}", request.method, request.path);
        let counters = self.metrics.entry(route).or_insert((0, 0));
        counters.0 += 1; // once per request, however many attempts it took
        if response.status >= 500 {
            counters.1 += 1;
        }
        self.log.push(format!(
            "{id} {} {} -> {} attempts={attempts}",
            log_safe(&request.method),
            log_safe(&request.path),
            response.status
        ));
        response.headers = without(&response.headers, REQUEST_ID_HEADER);
        response.headers.insert(REQUEST_ID_HEADER.to_string(), id);
        response
    }

    /// Counters per route, sorted by route.
    pub fn metrics(&self) -> Vec<RouteMetrics> {
        self.metrics
            .iter()
            .map(|(route, &(count, errors))| RouteMetrics {
                route: route.clone(),
                count,
                errors,
            })
            .collect()
    }

    /// One line per request: `"<id> <METHOD> <path> -> <status> attempts=<n>"`.
    pub fn log(&self) -> &[String] {
        &self.log
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::rc::Rc;

    /// An app answering `statuses` in order (repeating the last) that records
    /// every request it saw.
    fn scripted(statuses: &[u16]) -> (impl FnMut(&Request) -> Response, Rc<RefCell<Vec<Request>>>) {
        let seen = Rc::new(RefCell::new(Vec::new()));
        let log = Rc::clone(&seen);
        let statuses = statuses.to_vec();
        let app = move |req: &Request| {
            log.borrow_mut().push(req.clone());
            let i = (log.borrow().len() - 1).min(statuses.len() - 1);
            Response::new(statuses[i], "orders")
        };
        (app, seen)
    }

    #[test]
    fn adds_bearer_token_and_request_id() {
        let (app, seen) = scripted(&[200]);
        let mut s = Sidecar::new(app, SidecarConfig::new("s3cret", true));
        let res = s.handle(&Request::new("GET", "/orders"));
        let req = &seen.borrow()[0];
        assert_eq!(req.header("authorization"), Some("Bearer s3cret"));
        assert_eq!(req.header("x-request-id"), Some("req-1"));
        assert_eq!(
            (res.status, res.header("x-request-id")),
            (200, Some("req-1"))
        );
    }

    #[test]
    fn platform_token_replaces_a_client_header_in_any_case() {
        let (app, seen) = scripted(&[200]);
        let mut s = Sidecar::new(app, SidecarConfig::new("platform", true));
        let mut req = Request::new("GET", "/");
        req.headers
            .insert("Authorization".to_string(), "Bearer forged".to_string());
        s.handle(&req);
        let headers = &seen.borrow()[0].headers;
        let auth: Vec<_> = headers
            .iter()
            .filter(|(k, _)| k.eq_ignore_ascii_case("authorization"))
            .collect();
        assert_eq!(
            auth,
            vec![(&"authorization".to_string(), &"Bearer platform".to_string())]
        );
    }

    #[test]
    fn empty_token_passes_headers_through() {
        let (app, seen) = scripted(&[200]);
        let mut s = Sidecar::new(app, SidecarConfig::default());
        s.handle(&Request::new("GET", "/").with_header("authorization", "Bearer user"));
        assert_eq!(
            seen.borrow()[0].header("authorization"),
            Some("Bearer user")
        );
    }

    #[test]
    fn injected_ids_only_when_the_client_sent_none() {
        let (app, seen) = scripted(&[200]);
        let mut n = 0;
        let mut s = Sidecar::with_id_generator(app, SidecarConfig::default(), move || {
            n += 1;
            format!("id-{n}")
        });
        s.handle(&Request::new("GET", "/").with_header("X-Request-Id", "trace-7"));
        s.handle(&Request::new("GET", "/").with_header("x-request-id", ""));
        s.handle(&Request::new("GET", "/"));
        let ids: Vec<_> = seen
            .borrow()
            .iter()
            .map(|r| r.header("x-request-id").unwrap().to_string())
            .collect();
        assert_eq!(ids, ["trace-7", "id-1", "id-2"]);
    }

    #[test]
    fn failed_get_is_retried_exactly_once() {
        let (app, seen) = scripted(&[500, 502, 200]);
        let mut s = Sidecar::new(app, SidecarConfig::default());
        assert_eq!(s.handle(&Request::new("GET", "/orders")).status, 502);
        assert_eq!(seen.borrow().len(), 2);
        assert_eq!(s.log(), ["req-1 GET /orders -> 502 attempts=2"]);
    }

    #[test]
    fn client_errors_are_not_retried_and_not_counted_as_errors() {
        let (app, seen) = scripted(&[404]);
        let mut s = Sidecar::new(app, SidecarConfig::default());
        s.handle(&Request::new("GET", "/orders/9"));
        assert_eq!(seen.borrow().len(), 1);
        assert_eq!(s.metrics()[0].errors, 0);
    }

    #[test]
    fn retry_can_be_switched_off_and_posts_are_never_retried() {
        let (app, seen) = scripted(&[503, 200]);
        let mut s = Sidecar::new(app, SidecarConfig::new("", false));
        assert_eq!(s.handle(&Request::new("GET", "/")).status, 503);
        s.reconfigure(SidecarConfig::default());
        assert_eq!(s.handle(&Request::new("POST", "/")).status, 200);
        assert_eq!(seen.borrow().len(), 2);
    }

    #[test]
    fn metrics_are_per_route_and_sorted() {
        let mut s = Sidecar::new(
            |req: &Request| Response::new(if req.path == "/b" { 500 } else { 200 }, ""),
            SidecarConfig::new("", false),
        );
        for (method, path) in [("GET", "/b"), ("GET", "/a"), ("POST", "/a"), ("GET", "/b")] {
            s.handle(&Request::new(method, path));
        }
        let got: Vec<_> = s
            .metrics()
            .into_iter()
            .map(|m| (m.route, m.count, m.errors))
            .collect();
        assert_eq!(
            got,
            [
                ("GET /a".to_string(), 1, 0),
                ("GET /b".to_string(), 2, 2),
                ("POST /a".to_string(), 1, 0)
            ]
        );
    }

    #[test]
    fn reconfigure_changes_concerns_not_the_app() {
        let (app, seen) = scripted(&[200]);
        let mut s = Sidecar::new(app, SidecarConfig::new("old", true));
        s.handle(&Request::new("GET", "/"));
        s.reconfigure(SidecarConfig::new("rotated", false));
        assert_eq!(s.config(), &SidecarConfig::new("rotated", false));
        s.handle(&Request::new("GET", "/"));
        let tokens: Vec<_> = seen
            .borrow()
            .iter()
            .map(|r| r.header("authorization").unwrap().to_string())
            .collect();
        assert_eq!(tokens, ["Bearer old", "Bearer rotated"]);
    }
}
