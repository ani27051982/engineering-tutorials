# Named regressions for the resilience lessons (bulkhead, ratelimiter,
# timeout, fallback, healthcheck). Each test name says which bug it guards.
#
# Author: Animesh Kumar Dubey

test_that("bug: bulkhead release must hand the slot to the oldest queued call, not the newest", {
  # Popping the queue from the wrong end (LIFO) starves the first caller.
  b <- Bulkhead$new("payments", 1, 3)
  for (id in c("first", "second", "third")) b$acquire(id)
  expect_equal(b$release("first"), "second")
  expect_equal(b$release("second"), "third")
})

test_that("bug: bulkhead execute must release its slot when the call fails", {
  # Releasing only on success leaks one slot per failure until the bulkhead is dead.
  b <- Bulkhead$new("payments", 1, 0)
  for (i in 1:3) expect_error(b$execute(function() stop("payments down")), "payments down")
  expect_equal(b$execute(function() "still usable"), "still usable")
})

test_that("bug: bulkhead execute must not overtake queued calls", {
  b <- Bulkhead$new("payments", 1, 1)
  b$acquire("slow")
  expect_equal(b$acquire("waiting"), "queued")
  expect_error(b$execute(function() "jump the queue"), class = "bulkhead_full_error")
  expect_equal(b$release("slow"), "waiting")
})

test_that("bug: rate limiter must not lose fractional refill between requests", {
  # Refilling whole tokens and moving `last` to now drops the fraction each time.
  now <- 0
  limiter <- RateLimiter$new(1, 1, clock = function() now)
  limiter$try_acquire("k")
  now <- 600
  expect_false(limiter$try_acquire("k")$allowed)
  now <- 1000
  expect_true(limiter$try_acquire("k")$allowed)
})

test_that("bug: rate limiter retry_after must round up", {
  # Plain division (or a floor) tells the client to come back too early.
  now <- 0
  limiter <- RateLimiter$new(1, 3, clock = function() now)
  limiter$try_acquire("k")
  now <- now + limiter$try_acquire("k")$retry_after_ms
  expect_true(limiter$try_acquire("k")$allowed)
})

test_that("bug: rate limiter clock going backwards must not drain or double refill", {
  now <- 10000
  limiter <- RateLimiter$new(2, 1, clock = function() now)
  limiter$try_acquire("k")
  limiter$try_acquire("k")
  now <- 5000 # NTP stepped the clock back
  expect_equal(limiter$try_acquire("k")$retry_after_ms, 1000)
  now <- 10500 # only 500 ms really passed since 10000
  expect_false(limiter$try_acquire("k")$allowed)
})

test_that("bug: deadline must pass down the remaining budget, not the full budget", {
  clock <- ManualClock$new()
  deadline <- Deadline$new(clock$now, 1000)
  deadline$call(SimulatedDownstream$new(clock, 700, "a")$as_function())
  expect_error(deadline$call(SimulatedDownstream$new(clock, 700, "b")$as_function()),
               class = "call_timeout_error")
  expect_equal(clock$now(), 1000)
  expect_error(deadline$call(SimulatedDownstream$new(clock, 1, "c")$as_function()),
               class = "deadline_exceeded_error")
})

test_that("bug: fallback must not cache the default value", {
  # Caching the default hides real data: after one miss every later failure serves it.
  healthy <- FALSE
  chain <- FallbackChain$new(function(user) if (healthy) paste0("recs-", user) else stop("down"),
                             function() "bestsellers")
  expect_equal(chain$get("u1")$source, "default")
  healthy <- TRUE
  chain$get("u1")
  healthy <- FALSE
  expect_equal(chain$get("u1")$source, "cache")
})

test_that("bug: health check liveness must not depend on dependencies", {
  # Liveness running the database check restarts every instance during a DB outage.
  health <- HealthChecker$new(clock = function() 0, ttl_ms = 0)
  health$register("database", TRUE, function() check_down("connection refused"))
  expect_equal(health$readiness()$http_status, 503L)
  expect_equal(health$liveness()$http_status, 200L)
})

test_that("bug: health check cache must expire at exactly the ttl", {
  # An off-by-one (`<=`) serves a stale result one tick past the TTL.
  now <- 0
  answers <- list(check_up(), check_down("x"))
  health <- HealthChecker$new(clock = function() now, ttl_ms = 100)
  health$register("database", TRUE, function() {
    answer <- answers[[1]]
    answers <<- answers[-1]
    answer
  })
  health$readiness()
  now <- 100
  expect_equal(health$readiness()$status, "DOWN")
})
