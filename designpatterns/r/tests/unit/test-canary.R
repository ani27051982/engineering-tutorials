# Unit tests: stable hashing and CanaryRelease.
#
# Author: Animesh Kumar Dubey

ok_svc <- function(request) http_response(200L, "ok")
bad_svc <- function(request) http_response(500L, "bad")

test_that("fnv1a32 matches the contract's known values", {
  expect_equal(fnv1a32(""), 2166136261)
  expect_equal(fnv1a32("a"), 3826002220)
  expect_equal(fnv1a32("user-42"), 39875499)
  expect_equal(stable_bucket("user-42"), 99L)
  expect_equal(stable_bucket("\u65e5\u672c"), 21L)
})

test_that("every bucket is an integer in 0..99", {
  buckets <- vapply(sprintf("user-%d", 1:500), stable_bucket, 0L)
  expect_true(all(buckets >= 0L & buckets <= 99L))
  expect_gt(length(unique(buckets)), 90)
})

test_that("promote walks the stages and then refuses", {
  r <- CanaryRelease$new(ok_svc, ok_svc, 50)
  expect_equal(r$state(), "PENDING")
  expect_equal(r$percent(), 0L)
  expect_equal(vapply(1:5, function(i) r$promote(), 0L), CANARY_STAGES)
  expect_equal(r$state(), "COMPLETE")
  expect_error(r$promote(), class = "canary_error")
})

test_that("a user who saw the canary keeps seeing it as it grows", {
  r <- CanaryRelease$new(ok_svc, ok_svc, 50)
  users <- sprintf("user-%d", 1:200)
  r$promote(); r$promote()
  at5 <- users[vapply(users, function(u) r$route(u) == CANARY, TRUE)]
  r$promote()
  expect_true(all(vapply(at5, function(u) r$route(u) == CANARY, TRUE)))
})

test_that("too many canary errors roll back automatically", {
  r <- CanaryRelease$new(ok_svc, bad_svc, 100, min_requests = 2)
  r$promote()
  r$record(CANARY, FALSE)
  expect_equal(r$state(), "RUNNING") # below min_requests: not judged yet
  r$record(CANARY, TRUE)
  expect_equal(r$state(), "ROLLED_BACK")
  expect_equal(r$percent(), 0L)
  expect_error(r$promote(), class = "canary_error")
  expect_error(r$rollback(), class = "canary_error")
})

test_that("stable errors never count against the canary", {
  r <- CanaryRelease$new(bad_svc, ok_svc, 0)
  r$promote()
  for (i in 1:5) r$record(STABLE, FALSE)
  expect_equal(r$state(), "RUNNING")
  expect_equal(r$metrics(STABLE), list(requests = 5, errors = 5))
})

test_that("a complete release is no longer watched", {
  r <- CanaryRelease$new(ok_svc, ok_svc, 0)
  for (i in 1:5) r$promote()
  r$record(CANARY, FALSE)
  expect_equal(r$state(), "COMPLETE")
})

test_that("serve routes, calls, records and turns an error into a 502", {
  r <- CanaryRelease$new(ok_svc, function(request) stop("boom"), 1000)
  r$promote()
  user <- Find(function(u) r$route(u) == CANARY, sprintf("user-%d", 1:500))
  res <- r$serve(user, list(path = "/"))
  expect_equal(res$status, 502L)
  expect_equal(res$body, "canary error: boom")
  expect_equal(r$stage_metrics(), list(requests = 1, errors = 1))
})

test_that("bad settings and unknown versions are canary_errors", {
  expect_error(CanaryRelease$new(ok_svc, ok_svc, 1001), class = "canary_error")
  expect_error(CanaryRelease$new(ok_svc, ok_svc, -1), class = "canary_error")
  expect_error(CanaryRelease$new(ok_svc, ok_svc, 10, 0), class = "canary_error")
  r <- CanaryRelease$new(ok_svc, ok_svc, 10)
  expect_error(r$record("beta", TRUE), class = "canary_error")
  expect_error(r$metrics("beta"), class = "canary_error")
})
