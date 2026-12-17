# Unit tests: HealthChecker (liveness vs readiness, TTL cache).
#
# Author: Animesh Kumar Dubey

test_that("readiness aggregates UP, DEGRADED and DOWN", {
  db <- "UP"
  recs <- "UP"
  health <- HealthChecker$new(clock = function() 0, ttl_ms = 0)
  health$register("database", TRUE, function() check_result(db, "db"))
  health$register("recommendations", FALSE, function() check_result(recs, "recs"))
  expect_equal(health$readiness()$status, "UP")
  recs <- "DOWN"
  report <- health$readiness()
  expect_equal(c(report$status, report$http_status), c("DEGRADED", "200"))
  db <- "DOWN"
  report <- health$readiness()
  expect_equal(report$status, "DOWN")
  expect_equal(report$http_status, 503L)
  expect_true(report$components$database$critical)
  expect_equal(health$liveness()$http_status, 200L)
})

test_that("a check that errors is DOWN with the message as details", {
  health <- HealthChecker$new(clock = function() 0, ttl_ms = 0)
  health$register("payments-api", TRUE, function() stop("connection reset"))
  report <- health$readiness()
  expect_equal(report$status, "DOWN")
  expect_equal(report$components[["payments-api"]]$details, "check failed: connection reset")
})

test_that("results are cached for the ttl and re-run at exactly the ttl", {
  now <- 0
  runs <- 0
  health <- HealthChecker$new(clock = function() now, ttl_ms = 1000)
  health$register("database", TRUE, function() {
    runs <<- runs + 1
    check_up()
  })
  health$readiness()
  now <- 999
  health$readiness()
  expect_equal(runs, 1)
  now <- 1000
  health$readiness()
  expect_equal(runs, 2)
})

test_that("liveness uses only its own probe and is never cached", {
  runs <- 0
  alive <- FALSE
  health <- HealthChecker$new(clock = function() 0, ttl_ms = 1000,
                              liveness_probe = function() if (alive) check_up() else check_down("deadlocked"))
  health$register("database", TRUE, function() {
    runs <<- runs + 1
    check_up()
  })
  expect_equal(health$liveness()[c("status", "http_status")], list(status = "DOWN", http_status = 503L))
  alive <- TRUE
  expect_equal(health$liveness()$status, "UP")
  expect_length(health$liveness()$components, 0)
  expect_equal(runs, 0)
})

test_that("registration errors, negative ttl and an empty service", {
  expect_error(HealthChecker$new(function() 0, -1), "ttl_ms")
  health <- HealthChecker$new(function() 0, 0)
  expect_error(health$register("", TRUE, check_up), "empty")
  health$register("db", TRUE, check_up)
  expect_error(health$register("db", FALSE, check_up), "already registered")
  expect_equal(HealthChecker$new(function() 0, 0)$readiness()$status, "UP")
})

test_that("a DEGRADED answer from a single check counts as DOWN", {
  health <- HealthChecker$new(function() 0, 0)
  health$register("cache", FALSE, function() check_result("DEGRADED", "slow"))
  expect_equal(health$readiness()$components$cache$status, "DOWN")
})
