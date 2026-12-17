# Unit tests: Circuit Breaker (injected clock).
#
# Author: Animesh Kumar Dubey

#' Always-failing and always-succeeding calls.
fail <- function() stop("backend down")
ok <- function() "ok"

test_that("closed breaker passes results through", {
  cb <- CircuitBreaker$new(3, 1000)
  expect_equal(cb$call(ok), "ok")
  expect_equal(cb$state(), "CLOSED")
})

test_that("it opens after the threshold and rejects without calling", {
  cb <- CircuitBreaker$new(2, 1000, clock = function() 0)
  expect_error(cb$call(fail), "backend down")
  expect_error(cb$call(fail), "backend down")
  expect_equal(cb$state(), "OPEN")
  called <- FALSE
  err <- tryCatch(cb$call(function() called <<- TRUE), circuit_open_error = function(e) e)
  expect_s3_class(err, "circuit_open_error")
  expect_equal(err$status, 503L)
  expect_false(called)
})

test_that("a success resets the consecutive failure count", {
  cb <- CircuitBreaker$new(2, 1000)
  try(cb$call(fail), silent = TRUE)
  cb$call(ok)
  expect_equal(cb$failure_count(), 0L)
  try(cb$call(fail), silent = TRUE)
  expect_equal(cb$state(), "CLOSED")
})

test_that("after the timeout a successful trial closes it", {
  now <- 0
  cb <- CircuitBreaker$new(1, 100, clock = function() now)
  try(cb$call(fail), silent = TRUE)
  now <- 99
  expect_error(cb$call(ok), class = "circuit_open_error")
  now <- 100
  expect_equal(cb$call(ok), "ok")
  expect_equal(cb$state(), "CLOSED")
})

test_that("a failed trial re-opens with a fresh timeout", {
  now <- 0
  cb <- CircuitBreaker$new(1, 100, clock = function() now)
  try(cb$call(fail), silent = TRUE)
  now <- 150
  expect_error(cb$call(fail), "backend down")
  expect_equal(cb$state(), "OPEN")
  now <- 200 # only 50 ms after re-opening
  expect_error(cb$call(ok), class = "circuit_open_error")
})

test_that("invalid configuration is rejected", {
  expect_error(CircuitBreaker$new(0, 10), "failure_threshold")
  expect_error(CircuitBreaker$new(1, -1), "reset_timeout_ms")
})
