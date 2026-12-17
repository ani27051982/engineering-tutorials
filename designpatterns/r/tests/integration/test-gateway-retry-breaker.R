# Integration 1: API gateway -> retry -> circuit breaker -> flaky backend.
#
# One fake clock drives everything: the retry sleeper advances it, and the
# breaker reads it, so backoff delays really "pass time" for the breaker.
#
# Author: Animesh Kumar Dubey

#' Wire gateway, retry, breaker and a controllable backend on a fake clock.
#' @return list(gw, breaker, clock, backend)
build_stack <- function(failure_threshold = 3, reset_timeout_ms = 1000) {
  clock <- new.env()
  clock$now <- 0
  backend <- new.env()
  backend$healthy <- FALSE
  backend$calls <- 0L

  breaker <- CircuitBreaker$new(failure_threshold, reset_timeout_ms, clock = function() clock$now)
  policy <- retry_policy(max_attempts = 3, base_delay_ms = 10, multiplier = 2, max_delay_ms = 100)

  call_backend <- function() {
    backend$calls <- backend$calls + 1L
    if (!backend$healthy) stop("inventory backend timeout")
    http_response(200L, "stock: 12")
  }
  handler <- function(request) {
    with_retry(
      policy,
      function() breaker$call(call_backend),
      sleep = function(ms) clock$now <- clock$now + ms,
      # An open breaker will not heal within our short backoff: fail fast.
      retry_on = function(e) !inherits(e, "circuit_open_error")
    )
  }
  gw <- ApiGateway$new()
  gw$add_route("/inventory", "inventory-service")
  gw$register_service("inventory-service", handler)
  list(gw = gw, breaker = breaker, clock = clock, backend = backend)
}

test_that("healthy backend answers 200 through the whole chain", {
  s <- build_stack()
  s$backend$healthy <- TRUE
  res <- s$gw$handle(list(path = "/inventory/sku-1"))
  expect_equal(res$status, 200L)
  expect_equal(res$body, "stock: 12")
  expect_equal(s$breaker$state(), "CLOSED")
})

test_that("repeated failures open the breaker and the gateway answers 503", {
  s <- build_stack()
  first <- s$gw$handle(list(path = "/inventory/sku-1"))
  expect_equal(first$status, 502L)         # retries exhausted
  expect_equal(s$backend$calls, 3L)        # 3 attempts reached the backend
  expect_equal(s$breaker$state(), "OPEN")  # ...and tripped the breaker
  expect_equal(s$clock$now, 30)            # backoff 10 + 20 ms passed

  second <- s$gw$handle(list(path = "/inventory/sku-1"))
  expect_equal(second$status, 503L)        # rejected fast
  expect_equal(s$backend$calls, 3L)        # backend NOT called again
  expect_false(is.null(second$headers[["x-request-id"]]))
})

test_that("after the reset timeout a success closes the breaker", {
  s <- build_stack()
  s$gw$handle(list(path = "/inventory/a"))
  expect_equal(s$breaker$state(), "OPEN")
  s$clock$now <- s$clock$now + 1000
  s$backend$healthy <- TRUE
  res <- s$gw$handle(list(path = "/inventory/a"))
  expect_equal(res$status, 200L)
  expect_equal(s$breaker$state(), "CLOSED")
})

test_that("other routes are unaffected by the open breaker", {
  s <- build_stack()
  s$gw$add_route("/health", "health")
  s$gw$register_service("health", function(req) http_response(200L, "up"))
  s$gw$handle(list(path = "/inventory/a"))
  expect_equal(s$gw$handle(list(path = "/health"))$status, 200L)
  expect_equal(s$gw$handle(list(path = "/nothing"))$status, 404L)
})
