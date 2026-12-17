# Unit tests: Retry with exponential backoff (injected sleeper).
#
# Author: Animesh Kumar Dubey

#' Function that fails or succeeds per scripted outcome ("ok" = success).
flaky <- function(outcomes) {
  i <- 0
  function() {
    i <<- i + 1
    if (outcomes[[i]] == "ok") "done" else stop(paste("fail", i))
  }
}

test_that("success on first try never sleeps", {
  slept <- c()
  expect_equal(with_retry(retry_policy(3), flaky("ok"), sleep = function(ms) slept <<- c(slept, ms)), "done")
  expect_length(slept, 0)
})

test_that("delays grow exponentially and are capped", {
  slept <- c()
  p <- retry_policy(max_attempts = 5, base_delay_ms = 100, multiplier = 3, max_delay_ms = 1000)
  with_retry(p, flaky(c("f", "f", "f", "f", "ok")), sleep = function(ms) slept <<- c(slept, ms))
  expect_equal(slept, c(100, 300, 900, 1000))
})

test_that("exhaustion raises retry_exhausted_error with details", {
  slept <- c()
  err <- tryCatch(
    with_retry(retry_policy(3, 10, 2, 100), flaky(c("f", "f", "f")), sleep = function(ms) slept <<- c(slept, ms)),
    retry_exhausted_error = function(e) e
  )
  expect_equal(err$attempts, 3)
  expect_equal(conditionMessage(err$last_error), "fail 3")
  expect_equal(slept, c(10, 20)) # no sleep after the last attempt
})

test_that("non-retryable errors are raised immediately", {
  calls <- 0
  fn <- function() {
    calls <<- calls + 1
    stop(errorCondition("bad input", class = "validation_error"))
  }
  expect_error(
    with_retry(retry_policy(5), fn, sleep = function(ms) NULL, retry_on = function(e) !inherits(e, "validation_error")),
    class = "validation_error"
  )
  expect_equal(calls, 1)
})

test_that("jitter hook transforms each delay", {
  slept <- c()
  with_retry(retry_policy(3, 100, 2, 1000), flaky(c("f", "f", "ok")),
             sleep = function(ms) slept <<- c(slept, ms), jitter = function(d) d / 2)
  expect_equal(slept, c(50, 100))
})

test_that("policy validation", {
  expect_error(retry_policy(0), "max_attempts")
  expect_error(retry_policy(2, multiplier = 0.5), "multiplier")
  expect_error(retry_policy(2, base_delay_ms = 10, max_delay_ms = 5), "max_delay_ms")
  expect_equal(backoff_delay_ms(retry_policy(3, 100, 2, 300), 1), 100)
})
