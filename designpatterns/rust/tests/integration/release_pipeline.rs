//! One release of the orders service through all five deployment patterns.
//!
//! 1. **Strangler fig**: the monolith answers everything; `/orders` is first
//!    shadowed (no mismatches), then migrated to the new orders service.
//! 2. **Sidecar**: the new service is reached only through its sidecar, which
//!    adds the token and request ids, retries GETs once and keeps metrics.
//! 3. **Blue/green**: orders v1 runs on blue.
//! 4. **Feature flags**: v2 ships "express shipping" dark behind a flag.
//! 5. **Canary**: a broken v2.0 is rolled back automatically by its first
//!    error (the sidecar's retry then lands on stable, so the user never sees
//!    it); the fixed v2.1 is promoted 1 → 5 → 25 → 50 → 100 %.
//! 6. **Blue/green** cut-over: v2.1 goes to green, the canary is retired, the
//!    flag is opened, killed, and finally blue/green rolls back to v1.
//!
//! The pieces call each other through closures, so everything that is both
//! called and inspected lives in an `Rc<RefCell<_>>`. No borrow is held
//! while a request is in flight, which keeps the nested borrows
//! (router → sidecar → canary → blue/green) from ever overlapping.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::BTreeSet;
use std::rc::Rc;

use designpatterns::microservices::apigateway::{Request, Response};
use designpatterns::microservices::bluegreen::{BlueGreenDeployment, GREEN};
use designpatterns::microservices::canary::{CanaryRelease, CanaryState, CANARY, STABLE};
use designpatterns::microservices::featureflags::{
    EvaluationContext, FeatureFlags, FlagDefinition,
};
use designpatterns::microservices::sidecar::{Sidecar, SidecarConfig, AUTHORIZATION_HEADER};
use designpatterns::microservices::stranglerfig::{StranglerRouter, LEGACY, MODERN};

const USER_HEADER: &str = "x-user-id";

type Handler = Box<dyn FnMut(&Request) -> Response>;
type Shared<T> = Rc<RefCell<T>>;

fn users() -> Vec<String> {
    (1..=40).map(|i| format!("user-{i}")).collect()
}

fn monolith(request: &Request) -> Response {
    Response::new(200, &format!("order page {}", request.path))
}

/// A version of the new orders service; it knows nothing about tokens,
/// retries or metrics (the sidecar's job).
fn orders_service(
    version: &str,
    flags: Option<Shared<FeatureFlags>>,
    broken: bool,
) -> impl FnMut(&Request) -> Response + 'static {
    let version = version.to_string();
    move |request: &Request| {
        if request.path == "/health" {
            return Response::new(200, "ok");
        }
        assert_eq!(
            request.header(AUTHORIZATION_HEADER),
            Some("Bearer orders-token")
        );
        if broken {
            return Response::new(500, &format!("{version} crashed"));
        }
        let mut body = format!("order page {}", request.path);
        let user = request.header(USER_HEADER).unwrap_or("");
        if let Some(flags) = &flags {
            if flags
                .borrow()
                .is_enabled("express-shipping", &EvaluationContext::new(user), false)
            {
                body.push_str(" +express");
            }
        }
        Response::new(200, &body)
    }
}

/// Serves blue/green through a shared handle, so the canary's "stable" side
/// and the final cut-over hit the same deployment object.
fn via_deployment(deployment: &Shared<BlueGreenDeployment>) -> impl FnMut(&Request) -> Response {
    let deployment = Rc::clone(deployment);
    move |r: &Request| deployment.borrow_mut().handle(r)
}

fn via_canary(canary: &Shared<CanaryRelease>) -> Handler {
    let canary = Rc::clone(canary);
    Box::new(move |r: &Request| {
        let user = r.header(USER_HEADER).unwrap_or("").to_string();
        canary.borrow_mut().serve(&user, r)
    })
}

fn get(router: &mut StranglerRouter, user: &str, path: &str) -> Response {
    router.handle(&Request::new("GET", path).with_header(USER_HEADER, user))
}

#[test]
fn release_pipeline() {
    let flags: Shared<FeatureFlags> = Rc::default();
    flags
        .borrow_mut()
        .define(FlagDefinition {
            allowlist: vec!["user-1".to_string()],
            ..FlagDefinition::new("express-shipping")
        })
        .unwrap();
    let deployment = Rc::new(RefCell::new(BlueGreenDeployment::new(
        "v1",
        orders_service("v1", None, false),
    )));

    // What the sidecar fronts can be swapped (blue/green, then canary, then
    // blue/green again) without the sidecar or the router noticing.
    let entry: Shared<Handler> = Rc::new(RefCell::new(Box::new(via_deployment(&deployment))));
    let sidecar = {
        let entry = Rc::clone(&entry);
        Rc::new(RefCell::new(Sidecar::new(
            move |r: &Request| (entry.borrow_mut())(r),
            SidecarConfig::new("orders-token", true),
        )))
    };
    let mut router = {
        let sidecar = Rc::clone(&sidecar);
        StranglerRouter::new(monolith, move |r: &Request| sidecar.borrow_mut().handle(r))
    };
    let mut modern_requests = 0u64;

    // 1. Strangle /orders in: shadow first, then migrate.
    router.shadow("/orders").unwrap();
    assert_eq!(
        get(&mut router, "user-5", "/orders/42").body,
        "order page /orders/42"
    );
    modern_requests += 1;
    assert!(router.mismatches().is_empty());
    router.migrate("/orders").unwrap();
    assert_eq!(router.route("/orders/42"), MODERN);
    assert_eq!(router.route("/users/1"), LEGACY);

    // 2. A broken v2.0 as a canary: the first canary error rolls it back.
    let broken = Rc::new(RefCell::new(
        CanaryRelease::new(
            via_deployment(&deployment),
            orders_service("v2.0", Some(Rc::clone(&flags)), true),
            100,
            1,
        )
        .unwrap(),
    ));
    *entry.borrow_mut() = via_canary(&broken);
    assert_eq!(broken.borrow_mut().promote(), Ok(1));
    let canary_user = users()
        .into_iter()
        .find(|u| broken.borrow().route(u) == CANARY)
        .unwrap();
    let response = get(&mut router, &canary_user, "/orders/42");
    modern_requests += 1;
    // The sidecar retried the GET; by then the canary had rolled itself back.
    assert_eq!(response.status, 200);
    assert_eq!(broken.borrow().state(), CanaryState::RolledBack);
    assert_eq!(broken.borrow().metrics(CANARY).unwrap().errors, 1);
    assert_eq!(broken.borrow().metrics(STABLE).unwrap().requests, 1);

    // 3. The fixed v2.1 goes through every stage with healthy traffic.
    let canary = Rc::new(RefCell::new(
        CanaryRelease::new(
            via_deployment(&deployment),
            orders_service("v2.1", Some(Rc::clone(&flags)), false),
            100,
            5,
        )
        .unwrap(),
    ));
    *entry.borrow_mut() = via_canary(&canary);
    let mut seen_express = BTreeSet::new();
    let mut stages = Vec::new();
    while canary.borrow().state() != CanaryState::Complete {
        stages.push(canary.borrow_mut().promote().unwrap());
        for user in users() {
            let response = get(&mut router, &user, "/orders/42");
            modern_requests += 1;
            assert_eq!(response.status, 200);
            if response.body.ends_with("+express") {
                seen_express.insert(user);
            }
        }
    }
    assert_eq!(stages, vec![1, 5, 25, 50, 100]);
    // Shipped dark: only the allowlisted tester sees it.
    assert_eq!(seen_express, BTreeSet::from(["user-1".to_string()]));
    assert_eq!(canary.borrow().metrics(CANARY).unwrap().errors, 0);

    // 4. Blue/green cut-over to v2.1 and retire the canary.
    {
        let mut d = deployment.borrow_mut();
        assert_eq!(
            d.deploy(
                "v2.1",
                orders_service("v2.1", Some(Rc::clone(&flags)), false)
            ),
            Ok(GREEN)
        );
        assert_eq!(d.switch_over(), Ok(GREEN));
    }
    *entry.borrow_mut() = Box::new(via_deployment(&deployment));
    flags
        .borrow_mut()
        .set_rollout("express-shipping", 100)
        .unwrap();
    assert!(get(&mut router, "user-7", "/orders/42")
        .body
        .ends_with("+express"));
    flags.borrow_mut().kill("express-shipping").unwrap();
    assert!(!get(&mut router, "user-1", "/orders/42")
        .body
        .ends_with("+express"));
    modern_requests += 2;

    // 5. Instant rollback to v1 on blue.
    deployment.borrow_mut().rollback().unwrap();
    flags.borrow_mut().enable("express-shipping").unwrap();
    assert_eq!(
        get(&mut router, "user-1", "/orders/42").body,
        "order page /orders/42"
    );
    modern_requests += 1;

    // The sidecar saw every request to the new service and no error survived.
    let metrics = sidecar.borrow().metrics();
    assert_eq!(metrics.len(), 1);
    assert_eq!(metrics[0].route, "GET /orders/42");
    assert_eq!((metrics[0].count, metrics[0].errors), (modern_requests, 0));
    // Never migrated, so it never reached the sidecar.
    assert_eq!(
        get(&mut router, "user-1", "/users/1").body,
        "order page /users/1"
    );
    assert_eq!(sidecar.borrow().metrics()[0].count, modern_requests);
}
