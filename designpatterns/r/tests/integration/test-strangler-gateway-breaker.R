# Integration: API gateway -> strangler router -> circuit breaker -> new service.
#
# The gateway fronts the strangler router. The migrated route's new service is
# called through a circuit breaker. When the new service fails, the gateway
# answers 502 (the breaker re-raises the error), then 503 once the breaker is
# open (its error carries status 503) without calling the service. The
# operator rolls the route back to the legacy system (200 again); once the new
# service is healthy the route is migrated again and a half-open trial closes
# the breaker.
#
# Author: Animesh Kumar Dubey

test_that("the breaker trips and the route is rolled back to legacy", {
  clock <- new.env()
  clock$now <- 0
  service <- new.env()
  service$healthy <- TRUE
  service$calls <- 0L
  new_orders <- function(request) {
    service$calls <- service$calls + 1L
    if (!service$healthy) stop("orders-v2 unreachable")
    http_response(200L, paste("new", request$path))
  }
  breaker <- CircuitBreaker$new(failure_threshold = 2, reset_timeout_ms = 1000, clock = function() clock$now)
  router <- StranglerRouter$new(function(request) http_response(200L, paste("legacy", request$path)),
                                function(request) breaker$call(function() new_orders(request)))
  gateway <- ApiGateway$new()
  gateway$add_route("/", "shop")
  gateway$register_service("shop", router$handle)
  router$migrate("/orders")
  get <- function() gateway$handle(list(method = "GET", path = "/orders/1"))

  expect_equal(get()$body, "new /orders/1")

  service$healthy <- FALSE
  expect_equal(get()$status, 502L)
  expect_equal(get()$status, 502L)
  expect_equal(breaker$state(), "OPEN")
  calls <- service$calls
  expect_equal(get()$status, 503L) # fail fast, not called
  expect_equal(service$calls, calls)

  router$rollback("/orders")
  response <- get()
  expect_equal(response$status, 200L)
  expect_equal(response$body, "legacy /orders/1")
  expect_match(response$headers[["x-request-id"]], "^req-")

  service$healthy <- TRUE
  clock$now <- 1000
  router$migrate("/orders")
  expect_equal(get()$body, "new /orders/1")
  expect_equal(breaker$state(), "CLOSED")
})
