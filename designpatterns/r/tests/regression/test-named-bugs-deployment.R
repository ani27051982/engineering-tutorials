# Named regressions for the deployment patterns. Each test name is the bug;
# the comment says how it would creep back in.
#
# Author: Animesh Kumar Dubey

ok_app <- function(request) http_response(200L, "ok")

test_that("bug: sidecar must not retry a POST (the write would happen twice)", {
  calls <- 0L
  s <- Sidecar$new(function(request) { calls <<- calls + 1L; http_response(503L, "busy") },
                   SidecarConfig("t", TRUE))
  s$handle(list(method = "POST", path = "/orders"))
  expect_equal(calls, 1L)
})

test_that("bug: sidecar counts a retried request once, not once per attempt", {
  statuses <- c(500L, 200L)
  s <- Sidecar$new(function(request) { st <- statuses[[1]]; statuses <<- statuses[-1]; http_response(st) })
  s$handle(list(method = "GET", path = "/orders"))
  expect_equal(s$metrics(), list(list(route = "GET /orders", count = 1L, errors = 0L)))
})

test_that("bug: sidecar must keep a client's X-Request-Id, not add a second id", {
  seen <- NULL
  s <- Sidecar$new(function(request) { seen <<- request$headers; http_response(200L) })
  s$handle(list(method = "GET", path = "/", headers = list(`X-Request-Id` = "trace-1")))
  expect_equal(seen, list(`x-request-id` = "trace-1"))
})

test_that("bug: sidecar metrics must sort by bytes, not by the locale's collation", {
  s <- Sidecar$new(ok_app)
  for (p in c("/b", "/B", "/a")) s$handle(list(method = "GET", path = p))
  # In many locales "a" < "B" < "b"; every other language sorts "B" first.
  expect_equal(vapply(s$metrics(), function(m) m$route, ""), c("GET /B", "GET /a", "GET /b"))
})

test_that("bug: strangler shadow must not send writes to the modern service", {
  calls <- 0L
  r <- StranglerRouter$new(ok_app, function(request) { calls <<- calls + 1L; ok_app(request) })
  r$shadow("/orders")
  r$handle(list(method = "POST", path = "/orders"))
  expect_equal(calls, 0L)
})

test_that("bug: strangler prefix must not match inside a path segment", {
  r <- StranglerRouter$new(ok_app, ok_app)
  r$migrate("/orders")
  expect_equal(r$route("/ordersx"), LEGACY)
})

test_that("bug: strangler routes() on an empty router is empty, not '='", {
  # paste0() of zero-length vectors with a literal "=" returns "=".
  expect_equal(StranglerRouter$new(ok_app, ok_app)$routes(), character())
})

test_that("bug: blue/green deploy after a switch clears the rollback target", {
  svc <- function(v) function(request) http_response(200L, v)
  d <- BlueGreenDeployment$new("v1", svc("v1"))
  d$deploy("v2", svc("v2"))
  d$switch_over()
  d$deploy("v3", svc("v3")) # overwrites blue, which held v1
  expect_error(d$rollback(), class = "deployment_error")
  expect_equal(d$handle(list(path = "/"))$body, "v2")
})

test_that("bug: a failed health check must not leave a switch in progress", {
  d <- BlueGreenDeployment$new("v1", ok_app)
  d$deploy("v2", function(request) http_response(503L, "starting"))
  expect_error(d$begin_switch(), class = "deployment_error")
  expect_false(d$is_switching())
  expect_equal(d$deploy("v2.1", ok_app), GREEN)
})

test_that("bug: canary rate exactly at the threshold must not roll back (> not >=)", {
  r <- CanaryRelease$new(ok_app, ok_app, 100, 10)
  r$promote()
  for (i in 1:10) r$record(CANARY, i != 1) # 1 error in 10 = exactly 100 per mille
  expect_equal(r$state(), "RUNNING")
})

test_that("bug: fnv1a32 must not lose precision past 2^53 or call bitwXor above 2^31", {
  # A plain h * 16777619 on doubles rounds; bitwXor(h, b) gives NA with a warning.
  expect_equal(fnv1a32("user-1"), 4115888500)
  expect_equal(fnv1a32("foobar"), 3214735720)
})

test_that("bug: fnv1a32 hashes UTF-8 bytes, not characters", {
  expect_equal(fnv1a32("zo\u00eb"), 1125401212)
  expect_equal(stable_bucket("\u65e5\u672c"), 21L)
})

test_that("bug: canary stage metrics reset on promote", {
  r <- CanaryRelease$new(ok_app, ok_app, 500, 2)
  r$promote()
  r$record(CANARY, FALSE)
  r$promote()
  r$record(CANARY, TRUE)
  r$record(CANARY, TRUE)
  expect_equal(r$state(), "RUNNING")
  expect_equal(r$stage_metrics()$errors, 0)
})

test_that("bug: flag rollout bucket includes the flag name", {
  flags <- FeatureFlags$new()
  flags$define(FlagDefinition("new-checkout", rollout_percent = 30))
  flags$define(FlagDefinition("dark-mode", rollout_percent = 30))
  picks <- function(flag) vapply(sprintf("user-%d", 1:12), function(u) flags$is_enabled(flag, EvaluationContext(u)), TRUE)
  expect_false(identical(picks("new-checkout"), picks("dark-mode")))
})

test_that("bug: an anonymous user is never in a rollout or a list", {
  flags <- FeatureFlags$new()
  flags$define(FlagDefinition("search", allowlist = "", rollout_percent = 100))
  expect_equal(flags$evaluate("search", EvaluationContext(), TRUE)$reason, "default")
})

test_that("bug: a missing attribute must not match a rule (no partial $ matching)", {
  # context$attributes$country would partially match an attribute "country_code".
  flags <- FeatureFlags$new()
  flags$define(FlagDefinition("f", rules = list(AttributeRule("country", "DE", TRUE))))
  ctx <- EvaluationContext("u", list(country_code = "DE"))
  expect_equal(flags$evaluate("f", ctx, FALSE)$reason, "default")
})

test_that("bug: sidecar metrics before the first request failed instead of being empty", {
  # sort(NULL, method = "radix") is an error, and names() of an empty list is NULL.
  expect_equal(Sidecar$new(function(request) http_response(200L, ""))$metrics(), list())
})
