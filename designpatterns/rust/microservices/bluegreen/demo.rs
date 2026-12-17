//! Runnable demo of the Blue/Green lesson: two environments, one live; a new
//! version is deployed to the idle one, health-checked, and switched in one flip.
//!
//! Run it from `designpatterns/rust` with:
//!
//! ```bash
//! cargo run --example microservices_bluegreen
//! ```
//!
//! Rust can't put a `fn main` in a library module, so the demo lives in this
//! file next to the lesson and is registered in `Cargo.toml` as an example.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::bluegreen::BlueGreenDeployment;

/// A service whose `/health` answers `healthy`, and every other path its name.
fn service(name: &'static str, healthy: bool) -> impl FnMut(&Request) -> Response {
    move |r: &Request| {
        if r.path == "/health" {
            if healthy {
                Response::new(200, "ok")
            } else {
                Response::new(500, "db down")
            }
        } else {
            Response::new(200, name)
        }
    }
}

/// Deploys v2 to green, switches over, rolls back, then tries an unhealthy v3
/// and shows that the live environment is untouched; plus the step-by-step switch.
fn main() {
    println!("== Blue/Green ==");

    let mut deployment = BlueGreenDeployment::new("v1", service("v1", true));
    let serve = |d: &mut BlueGreenDeployment| d.handle(&Request::new("GET", "/")).body;
    println!(
        "new(v1) -> live {}, idle {}, serving {:?}",
        deployment.live(),
        deployment.idle(),
        serve(&mut deployment)
    );

    println!(
        "deploy(v2) -> {:?}",
        deployment.deploy("v2", service("v2", true))
    );
    // Deploying touches only the idle side: users still get v1.
    println!(
        "  serving {:?}, version_of(green) {:?}",
        serve(&mut deployment),
        deployment.version_of("green")
    );
    println!(
        "switch_over() -> {:?}, serving {:?}",
        deployment.switch_over(),
        serve(&mut deployment)
    );

    // v1 was never stopped, so rollback is one flip back.
    println!(
        "rollback() -> {:?}, serving {:?}",
        deployment.rollback(),
        serve(&mut deployment)
    );

    // An unhealthy version never receives traffic.
    println!(
        "deploy(v3 unhealthy) -> {:?}",
        deployment.deploy("v3", service("v3", false))
    );
    match deployment.switch_over() {
        Ok(env) => println!("switch_over() -> unexpected {env}"),
        Err(e) => println!(
            "switch_over() -> error: {e}; live still {}, serving {:?}, switching {}",
            deployment.live(),
            serve(&mut deployment),
            deployment.is_switching()
        ),
    }

    // The switch can also be done in steps, e.g. to drain connections between them.
    let _ = deployment.deploy("v4", service("v4", true));
    println!(
        "deploy(v4); begin_switch() -> {:?}, is_switching {}",
        deployment.begin_switch(),
        deployment.is_switching()
    );
    // Edge case: only one switch may be in progress at a time.
    println!(
        "begin_switch() again -> {:?}",
        deployment.begin_switch().map_err(|e| e.to_string())
    );
    println!(
        "complete_switch() -> {:?}, serving {:?}",
        deployment.complete_switch(),
        serve(&mut deployment)
    );

    // Error paths.
    println!(
        "complete_switch() with none started -> {:?}",
        deployment.complete_switch().map_err(|e| e.to_string())
    );
    println!(
        "version_of(\"red\") -> {:?}",
        deployment.version_of("red").map_err(|e| e.to_string())
    );
}
