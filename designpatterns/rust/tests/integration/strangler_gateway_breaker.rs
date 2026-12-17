//! API gateway → strangler router → circuit breaker → new service.
//!
//! The gateway fronts the strangler router. The migrated route's new service
//! is called through a circuit breaker. When the new service fails, the
//! breaker opens and the router's modern side answers 503 without calling it;
//! the operator rolls the route back to the legacy system (200 again), and
//! once the new service is healthy the route is migrated again and a
//! half-open trial closes the breaker.
//!
//! Rust has no exceptions, so the breaker's `Result` is mapped to a status in
//! the modern closure: an inner failure is 502, "circuit open" is 503.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell};
use std::rc::Rc;

use designpatterns::microservices::apigateway::{ApiGateway, Request, Response};
use designpatterns::microservices::circuitbreaker::{
    CircuitBreaker, CircuitError, CircuitState, ManualClock,
};
use designpatterns::microservices::stranglerfig::StranglerRouter;

#[derive(Clone, Default)]
struct NewOrdersService {
    unhealthy: Rc<Cell<bool>>,
    calls: Rc<Cell<u32>>,
}

impl NewOrdersService {
    fn call(&self, request: &Request) -> Result<String, String> {
        self.calls.set(self.calls.get() + 1);
        if self.unhealthy.get() {
            Err("orders-v2 unreachable".to_string())
        } else {
            Ok(format!("new {}", request.path))
        }
    }
}

#[test]
fn breaker_trips_and_the_route_is_rolled_back_to_legacy() {
    let clock = ManualClock::new(0);
    let service = NewOrdersService::default();
    let breaker = Rc::new(RefCell::new(CircuitBreaker::new(2, 1_000, clock.clone())));
    let router = {
        let (service, breaker) = (service.clone(), Rc::clone(&breaker));
        Rc::new(RefCell::new(StranglerRouter::new(
            |r: &Request| Response::new(200, &format!("legacy {}", r.path)),
            move |r: &Request| match breaker.borrow_mut().call(|| service.call(r)) {
                Ok(body) => Response::new(200, &body),
                Err(CircuitError::Open) => Response::new(503, "circuit open"),
                Err(CircuitError::Inner(e)) => Response::new(502, &e),
            },
        )))
    };
    let mut gateway = ApiGateway::new();
    gateway.route("/", "shop");
    {
        let router = Rc::clone(&router);
        gateway.register("shop", move |r: &Request| router.borrow_mut().handle(r));
    }
    let get = |gateway: &mut ApiGateway| gateway.handle(Request::new("GET", "/orders/1"));
    router.borrow_mut().migrate("/orders").unwrap();

    assert_eq!(get(&mut gateway).body, "new /orders/1");

    service.unhealthy.set(true);
    assert_eq!(get(&mut gateway).status, 502);
    assert_eq!(get(&mut gateway).status, 502);
    assert_eq!(breaker.borrow().state(), CircuitState::Open);
    let calls = service.calls.get();
    assert_eq!(get(&mut gateway).status, 503, "fail fast");
    assert_eq!(
        service.calls.get(),
        calls,
        "open breaker must not call the service"
    );

    router.borrow_mut().rollback("/orders").unwrap();
    let response = get(&mut gateway);
    assert_eq!(
        (response.status, response.body.as_str()),
        (200, "legacy /orders/1")
    );
    assert!(response.header("x-request-id").unwrap().starts_with("req-"));

    service.unhealthy.set(false);
    clock.advance(1_000);
    router.borrow_mut().migrate("/orders").unwrap();
    assert_eq!(get(&mut gateway).body, "new /orders/1");
    assert_eq!(breaker.borrow().state(), CircuitState::Closed);
}
