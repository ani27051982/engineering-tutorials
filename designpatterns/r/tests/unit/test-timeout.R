# Unit tests: ManualClock, SimulatedDownstream, TimeLimiter and Deadline.
#
# Author: Animesh Kumar Dubey

test_that("a simulated downstream takes its duration, or only the timeout", {
  clock <- ManualClock$new()
  downstream <- SimulatedDownstream$new(clock, 200, "ok")
  expect_equal(downstream$call(200), "ok") # exactly at the timeout is in time
  expect_equal(clock$now(), 200)
  expect_error(downstream$call(150), class = "call_timeout_error")
  expect_equal(clock$now(), 350)
  expect_error(SimulatedDownstream$new(clock, -1, "x"), "duration_ms")
})

test_that("the time limiter discards a late answer", {
  clock <- ManualClock$new()
  limiter <- TimeLimiter$new(clock$now)
  # A downstream that ignores its timeout and answers after 500 ms.
  late <- function(timeout_ms) {
    clock$advance(500)
    "late"
  }
  err <- tryCatch(limiter$call(100, late), call_timeout_error = function(e) e)
  expect_equal(err$timeout_ms, 100)
  expect_error(limiter$call(0, function(t) "x"), "timeout_ms")
  expect_error(limiter$call(10, function(t) stop("boom")), "boom")
})

test_that("a deadline passes down only what is left and then stops", {
  clock <- ManualClock$new()
  deadline <- Deadline$new(clock$now, 1000)
  given <- c()
  call_with <- function(duration) {
    downstream <- SimulatedDownstream$new(clock, duration, duration)
    function(timeout_ms) {
      given <<- c(given, timeout_ms)
      downstream$call(timeout_ms)
    }
  }
  expect_equal(deadline$call(call_with(600)), 600)
  expect_error(deadline$call(call_with(700)), class = "call_timeout_error")
  expect_error(deadline$call(call_with(50)), class = "deadline_exceeded_error")
  expect_equal(given, c(1000, 400)) # the third call was never made
  expect_true(deadline$is_expired())
})

test_that("a per-call timeout caps the call but never exceeds the budget", {
  clock <- ManualClock$new()
  deadline <- Deadline$new(clock$now, 300)
  slow <- SimulatedDownstream$new(clock, 250, "x")$as_function()
  expect_equal(deadline$call(slow, timeout_ms = 1000), "x")
  err <- tryCatch(deadline$call(slow, timeout_ms = 1000), call_timeout_error = function(e) e)
  expect_equal(err$timeout_ms, 50)
  fresh <- Deadline$new(clock$now, 1000)
  expect_error(fresh$call(slow, timeout_ms = 100), class = "call_timeout_error")
  expect_equal(fresh$remaining_ms(), 900)
  expect_error(fresh$call(slow, timeout_ms = 0), "timeout_ms")
})

test_that("budget errors and a zero budget", {
  clock <- ManualClock$new(5)
  expect_error(Deadline$new(clock$now, -1), "budget_ms")
  deadline <- Deadline$new(clock$now, 0)
  expect_true(deadline$is_expired())
  expect_error(deadline$call(function(t) "x"), class = "deadline_exceeded_error")
})
