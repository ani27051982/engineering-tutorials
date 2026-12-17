# Unit tests: Proxy (caching and access control).
#
# Author: Animesh Kumar Dubey

#' Fresh backend with two keys.
backend <- function() SlowDataService$new(list(a = "alpha", b = "beta"))

test_that("caching proxy calls the backend once per key", {
  svc <- backend()
  proxy <- CachingProxy$new(svc)
  expect_equal(proxy$fetch("a"), "alpha")
  expect_equal(proxy$fetch("a"), "alpha")
  expect_equal(proxy$fetch("b"), "beta")
  expect_equal(svc$calls, 2L)
  expect_equal(c(proxy$hits, proxy$misses), c(1L, 2L))
})

test_that("entries expire after the TTL using the injected clock", {
  now <- 0
  svc <- backend()
  proxy <- CachingProxy$new(svc, ttl_ms = 100, clock = function() now)
  proxy$fetch("a")
  now <- 99
  proxy$fetch("a")
  expect_equal(svc$calls, 1L)
  now <- 100
  proxy$fetch("a")
  expect_equal(svc$calls, 2L)
})

test_that("invalidate forces a fresh read", {
  svc <- backend()
  proxy <- CachingProxy$new(svc)
  proxy$fetch("a")
  svc$put("a", "ALPHA")
  expect_equal(proxy$fetch("a"), "alpha") # stale until invalidated
  proxy$invalidate("a")
  expect_equal(proxy$fetch("a"), "ALPHA")
  proxy$invalidate()
  proxy$fetch("a")
  expect_equal(svc$calls, 3L)
})

test_that("errors are not cached", {
  svc <- backend()
  proxy <- CachingProxy$new(svc)
  expect_error(proxy$fetch("zzz"), class = "key_not_found_error")
  expect_error(proxy$fetch("zzz"), class = "key_not_found_error")
  expect_equal(svc$calls, 2L)
})

test_that("the injected sleeper receives the simulated latency", {
  slept <- c()
  svc <- SlowDataService$new(list(a = 1), delay_ms = 250, sleep = function(ms) slept <<- c(slept, ms))
  svc$fetch("a")
  expect_equal(slept, 250)
})

test_that("access-control proxy blocks without touching the backend", {
  svc <- backend()
  expect_error(AccessControlProxy$new(svc, role = "guest")$fetch("a"), class = "access_denied_error")
  expect_equal(svc$calls, 0L)
  expect_equal(AccessControlProxy$new(svc, role = "admin")$fetch("a"), "alpha")
})
