//! Runnable demo of the Strangler Fig lesson: a router sends each path prefix
//! to the legacy monolith or the new service, migrating one slice at a time.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_stranglerfig
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::stranglerfig::{StranglerError, StranglerRouter};

/// Shadows a route (legacy answers, modern is compared), migrates another,
/// rolls it back, and shows the router's validation errors.
fn main() {
    println!("== Strangler Fig ==");

    let mut router = StranglerRouter::new(
        |r: &Request| Response::new(200, &format!("legacy:{}", r.path)),
        |r: &Request| {
            // The new search service differs on one query: shadowing finds it.
            if r.path == "/search/old" {
                Response::new(404, "not found")
            } else {
                Response::new(200, &format!("legacy:{}", r.path))
            }
        },
    );

    let show = |label: &str, r: Result<(), StranglerError>| match r {
        Ok(()) => println!("{label} -> ok"),
        Err(e) => println!("{label} -> error: {e}"),
    };

    show("shadow(/search)", router.shadow("/search"));
    show("migrate(/orders)", router.migrate("/orders"));
    println!("routes() -> {:?}", router.routes());

    for path in [
        "/search/new",
        "/search/old",
        "/orders/7",
        "/ordersX",
        "/users/1",
    ] {
        println!("route({path}) -> {}", router.route(path));
    }

    // In shadow mode the user always gets the legacy answer...
    for path in ["/search/new", "/search/old"] {
        let res = router.handle(&Request::new("GET", path));
        println!("handle(GET {path}) -> {} {:?}", res.status, res.body);
    }
    // ...and differences are recorded for the team to fix before migrating.
    println!("mismatches() -> {:?}", router.mismatches());

    // Rollback is a one-line switch back to the monolith.
    show("rollback(/orders)", router.rollback("/orders"));
    println!(
        "route(/orders/7) after rollback -> {}",
        router.route("/orders/7")
    );

    // Error paths.
    show(
        "migrate(\"orders\") (no leading slash)",
        router.migrate("orders"),
    );
    show("shadow(/search) again", router.shadow("/search"));
    show("rollback(/billing)", router.rollback("/billing"));
}
