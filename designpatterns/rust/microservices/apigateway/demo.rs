//! Runnable demo of the API Gateway lesson: one entry point routes requests by
//! path prefix to in-process services and stamps a request id on each.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_apigateway
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::apigateway::{ApiGateway, Request, Response, REQUEST_ID_HEADER};

/// Routes requests to two services, shows longest-prefix routing, the
/// request id, a 404 for an unknown path and a 502 for a missing service.
fn main() {
    println!("== API Gateway ==");

    let mut gw = ApiGateway::new();
    gw.route("/users", "user-service");
    gw.route("/users/admin", "admin-service");
    gw.route("/orders", "order-service");
    gw.register("user-service", |req: &Request| {
        Response::new(200, &format!("user-service saw {}", req.path))
    });
    gw.register("admin-service", |req: &Request| {
        Response::new(200, &format!("admin-service saw {}", req.path))
    });
    // order-service is routed but never registered, to show the error path.

    let print = |label: &str, res: &Response| {
        println!(
            "{label} -> {} {:?} ({}={:?})",
            res.status,
            res.body,
            REQUEST_ID_HEADER,
            res.header(REQUEST_ID_HEADER)
        )
    };

    print("GET /users/7", &gw.handle(Request::new("GET", "/users/7")));
    // The longest matching prefix wins.
    print(
        "GET /users/admin/stats",
        &gw.handle(Request::new("GET", "/users/admin/stats")),
    );
    // A prefix only matches whole path segments: /usersX is not /users.
    print("GET /usersX", &gw.handle(Request::new("GET", "/usersX")));

    // A client-supplied request id is kept, so a trace can start upstream.
    let traced = Request::new("GET", "/users/1").with_header(REQUEST_ID_HEADER, "abc-123");
    print("GET /users/1 with x-request-id", &gw.handle(traced));

    println!(
        "routes().resolve(\"/orders/9\") -> {:?}",
        gw.routes().resolve("/orders/9")
    );
    print(
        "GET /orders/9 (no handler)",
        &gw.handle(Request::new("GET", "/orders/9")),
    );
}
