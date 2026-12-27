//! # API Gateway
//!
//! One entry point in front of many services. The [`ApiGateway`]:
//!
//! 1. finds the service for a path with a [`RouteTable`] (longest prefix wins,
//!    matched on whole path segments),
//! 2. stamps the request with an `x-request-id` header (kept if the client
//!    already sent one, so a trace id survives every hop),
//! 3. forwards it to the handler registered for that service, and
//! 4. copies the request id onto the response.
//!
//! Routing rules (`designpatterns/fixtures/regression/apigateway.json`):
//!
//! * A prefix matches a path when they are equal or the path continues with
//!   `/` right after the prefix. So `/users` matches `/users/42` but **not**
//!   `/usersx`. A plain `starts_with` gets that wrong.
//! * The prefix `/` is a catch-all.
//! * The longest matching prefix wins; on a tie the route added first wins.
//! * No match: the gateway answers 404.
//!
//! Everything is in-process: services are closures, not sockets, so tests are
//! fast and deterministic. (The Java, Python, Node.js and Go versions also run
//! a test over real localhost HTTP; Rust's standard library has no HTTP
//! server, and this crate avoids dependencies.)
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// Header that carries the correlation id across services.
pub const REQUEST_ID_HEADER: &str = "x-request-id";

/// Maps path prefixes to service names.
///
/// ```
/// use designpatterns::microservices::apigateway::RouteTable;
/// let mut routes = RouteTable::new();
/// routes.add("/users", "user-service");
/// routes.add("/users/admin", "admin-service");
/// assert_eq!(routes.resolve("/users/admin/audit"), Some("admin-service"));
/// assert_eq!(routes.resolve("/usersx"), None);
/// ```
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct RouteTable {
    // A Vec, not a map: insertion order breaks ties between equal prefixes.
    routes: Vec<(String, String)>,
}

impl RouteTable {
    /// An empty table (every path resolves to `None`).
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds a route from `prefix` to `service`.
    pub fn add(&mut self, prefix: &str, service: &str) {
        self.routes.push((prefix.to_string(), service.to_string()));
    }

    /// Whether `prefix` matches `path` on a segment boundary.
    fn matches(prefix: &str, path: &str) -> bool {
        prefix == "/"
            || path == prefix
            || (path.starts_with(prefix) && path.as_bytes().get(prefix.len()) == Some(&b'/'))
    }

    /// The service for `path`, or `None` if no route matches.
    /// Linear scan, O(routes × prefix length); a trie would be O(path length)
    /// for very large tables.
    pub fn resolve(&self, path: &str) -> Option<&str> {
        let mut best: Option<&(String, String)> = None;
        for route in &self.routes {
            let longer = best.is_none_or(|b| route.0.len() > b.0.len());
            if longer && Self::matches(&route.0, path) {
                best = Some(route);
            }
        }
        best.map(|(_, service)| service.as_str())
    }
}

/// A minimal HTTP-like request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Request {
    /// Method, e.g. `"GET"`.
    pub method: String,
    /// Path, e.g. `"/users/42"`.
    pub path: String,
    /// Headers with lower-case names (HTTP header names are case-insensitive).
    pub headers: BTreeMap<String, String>,
    /// Body text (empty for none).
    pub body: String,
}

impl Request {
    /// A request with no headers and no body.
    pub fn new(method: &str, path: &str) -> Self {
        Request {
            method: method.to_string(),
            path: path.to_string(),
            headers: BTreeMap::new(),
            body: String::new(),
        }
    }

    /// Adds a header (name stored lower-case) and returns `self` for chaining.
    pub fn with_header(mut self, name: &str, value: &str) -> Self {
        self.headers
            .insert(name.to_ascii_lowercase(), value.to_string());
        self
    }

    /// Value of a header, looked up case-insensitively.
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .get(&name.to_ascii_lowercase())
            .map(String::as_str)
    }
}

/// A minimal HTTP-like response.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Response {
    /// Status code, e.g. 200, 404, 503.
    pub status: u16,
    /// Headers with lower-case names.
    pub headers: BTreeMap<String, String>,
    /// Body text.
    pub body: String,
}

impl Response {
    /// A response with the given status and body and no headers.
    pub fn new(status: u16, body: &str) -> Self {
        Response {
            status,
            headers: BTreeMap::new(),
            body: body.to_string(),
        }
    }

    /// Value of a header, looked up case-insensitively.
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .get(&name.to_ascii_lowercase())
            .map(String::as_str)
    }
}

/// A backend service as the gateway sees it.
pub type ServiceHandler = Box<dyn FnMut(&Request) -> Response>;

/// The gateway: routing, request ids and forwarding.
///
/// ```
/// use designpatterns::microservices::apigateway::*;
/// let mut gw = ApiGateway::new();
/// gw.route("/users", "user-service");
/// gw.register("user-service", |req: &Request| Response::new(200, &format!("user {}", req.path)));
/// let res = gw.handle(Request::new("GET", "/users/7"));
/// assert_eq!((res.status, res.body.as_str()), (200, "user /users/7"));
/// assert_eq!(res.header("x-request-id"), Some("req-1"));
/// assert_eq!(gw.handle(Request::new("GET", "/nope")).status, 404);
/// ```
pub struct ApiGateway {
    routes: RouteTable,
    services: BTreeMap<String, ServiceHandler>,
    // Deterministic ids keep tests reproducible; production would use UUIDs.
    next_request_id: u64,
}

impl fmt::Debug for ApiGateway {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ApiGateway")
            .field("routes", &self.routes)
            .field("services", &self.services.keys().collect::<Vec<_>>())
            .field("next_request_id", &self.next_request_id)
            .finish()
    }
}

impl Default for ApiGateway {
    fn default() -> Self {
        Self::new()
    }
}

impl ApiGateway {
    /// A gateway with no routes and no services.
    pub fn new() -> Self {
        ApiGateway {
            routes: RouteTable::new(),
            services: BTreeMap::new(),
            next_request_id: 1,
        }
    }

    /// Adds a route (see [`RouteTable::add`]).
    pub fn route(&mut self, prefix: &str, service: &str) {
        self.routes.add(prefix, service);
    }

    /// Registers (or replaces) the handler for a service name.
    pub fn register(&mut self, service: &str, handler: impl FnMut(&Request) -> Response + 'static) {
        self.services.insert(service.to_string(), Box::new(handler));
    }

    /// Read access to the route table.
    pub fn routes(&self) -> &RouteTable {
        &self.routes
    }

    /// Routes and forwards one request.
    ///
    /// * 404 when no route matches the path.
    /// * 502 (Bad Gateway) when a route matches but its service has no handler.
    /// * Otherwise whatever the service answers.
    ///
    /// Every response carries the request id.
    pub fn handle(&mut self, mut request: Request) -> Response {
        let request_id = match request.header(REQUEST_ID_HEADER) {
            Some(existing) if !existing.is_empty() => existing.to_string(),
            _ => {
                let id = format!("req-{}", self.next_request_id);
                self.next_request_id += 1;
                id
            }
        };
        request
            .headers
            .insert(REQUEST_ID_HEADER.to_string(), request_id.clone());

        let mut response = match self.routes.resolve(&request.path) {
            None => Response::new(404, &format!("no route for {}", request.path)),
            Some(service) => match self.services.get_mut(service) {
                None => Response::new(502, &format!("service {service} is not registered")),
                Some(handler) => handler(&request),
            },
        };
        response
            .headers
            .insert(REQUEST_ID_HEADER.to_string(), request_id);
        response
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn table() -> RouteTable {
        let mut t = RouteTable::new();
        t.add("/users", "user-service");
        t.add("/users/admin", "admin-service");
        t.add("/orders", "order-service");
        t
    }

    #[test]
    fn longest_prefix_wins() {
        let t = table();
        assert_eq!(t.resolve("/users"), Some("user-service"));
        assert_eq!(t.resolve("/users/42"), Some("user-service"));
        assert_eq!(t.resolve("/users/admin"), Some("admin-service"));
        assert_eq!(t.resolve("/users/admin/audit"), Some("admin-service"));
    }

    #[test]
    fn prefix_must_end_on_a_segment_boundary() {
        assert_eq!(table().resolve("/usersx"), None);
        assert_eq!(table().resolve("/orders7"), None);
    }

    #[test]
    fn root_is_a_catch_all() {
        let mut t = table();
        t.add("/", "web");
        assert_eq!(t.resolve("/usersx"), Some("web"));
        assert_eq!(t.resolve("/"), Some("web"));
        assert_eq!(t.resolve("/orders/1"), Some("order-service"));
        assert_eq!(table().resolve("/"), None);
    }

    #[test]
    fn first_route_wins_a_tie() {
        let mut t = RouteTable::new();
        t.add("/a", "first");
        t.add("/a", "second");
        assert_eq!(t.resolve("/a/b"), Some("first"));
    }

    #[test]
    fn gateway_forwards_with_request_id() {
        let mut gw = ApiGateway::new();
        gw.route("/echo", "echo");
        gw.register("echo", |req: &Request| {
            Response::new(200, req.header("X-Request-Id").unwrap_or("missing"))
        });
        let first = gw.handle(Request::new("GET", "/echo"));
        let second = gw.handle(Request::new("GET", "/echo/x"));
        assert_eq!(first.body, "req-1");
        assert_eq!(second.body, "req-2");
        assert_eq!(second.header("x-request-id"), Some("req-2"));
    }

    #[test]
    fn incoming_request_id_is_preserved() {
        let mut gw = ApiGateway::new();
        gw.route("/", "any");
        gw.register("any", |_: &Request| Response::new(204, ""));
        let res = gw.handle(Request::new("GET", "/x").with_header("X-Request-ID", "trace-9"));
        assert_eq!(res.header("x-request-id"), Some("trace-9"));
        // The gateway's own counter was not consumed.
        let next = gw.handle(Request::new("GET", "/y"));
        assert_eq!(next.header("x-request-id"), Some("req-1"));
    }

    #[test]
    fn missing_route_and_missing_handler() {
        let mut gw = ApiGateway::new();
        gw.route("/orders", "order-service");
        assert_eq!(gw.handle(Request::new("GET", "/users")).status, 404);
        let res = gw.handle(Request::new("GET", "/orders/1"));
        assert_eq!(res.status, 502);
        assert!(res.header("x-request-id").is_some());
    }
}
