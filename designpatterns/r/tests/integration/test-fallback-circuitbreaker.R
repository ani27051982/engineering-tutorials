# Integration: fallback chain over the existing retry and circuit breaker
# lessons, plus a health check.
#
# The recommendations primary is retry -> circuit breaker -> engine. While the
# engine is down the breaker opens, the fallback serves each user's last known
# good list without touching the engine, and readiness reports the open
# breaker as a non-critical DOWN component (DEGRADED). After the reset timeout
# one successful trial closes the breaker and fresh results flow again.
#
# Author: Animesh Kumar Dubey

test_that("an open breaker is served by the fallback and reported as degraded", {
  now <- 0
  engine <- new.env()
  engine$healthy <- TRUE
  engine$calls <- 0
  recommend <- function(user) {
    engine$calls <- engine$calls + 1
    if (!engine$healthy) stop("engine unavailable")
    sprintf("recs-%s-%d", user, engine$calls)
  }
  breaker <- CircuitBreaker$new(failure_threshold = 2, reset_timeout_ms = 1000, clock = function() now)
  slept <- c()
  policy <- retry_policy(max_attempts = 2, base_delay_ms = 10, max_delay_ms = 10)
  chain <- FallbackChain$new(
    function(user) {
      with_retry(policy, function() breaker$call(function() recommend(user)),
                 sleep = function(ms) slept <<- c(slept, ms),
                 # An open breaker is failing fast on purpose: do not retry it.
                 retry_on = function(e) !inherits(e, "circuit_open_error"))
    },
    function() "bestsellers"
  )
  health <- HealthChecker$new(function() now, ttl_ms = 0)
  health$register("recommendations-breaker", FALSE, function() {
    if (breaker$state() == "OPEN") check_down("circuit open") else check_up()
  })

  first <- chain$get("u1")
  expect_equal(first$source, "primary")

  engine$healthy <- FALSE
  # Two retried failures trip the breaker; the user still gets their last good list.
  expect_equal(chain$get("u1"), list(value = first$value, source = "cache"))
  expect_equal(breaker$state(), "OPEN")
  expect_equal(health$readiness()$status, "DEGRADED")

  calls_when_open <- engine$calls
  expect_equal(chain$get("u1")$source, "cache")
  expect_equal(chain$get("u2")$source, "default")
  expect_equal(engine$calls, calls_when_open) # the breaker kept the engine untouched

  engine$healthy <- TRUE
  now <- 1000
  fresh <- chain$get("u1")
  expect_equal(fresh$source, "primary")
  expect_false(identical(fresh$value, first$value))
  expect_equal(health$readiness()$status, "UP")
  expect_equal(slept, 10)
})
