# Unit tests: RateLimiter (token bucket per API key, injected clock).
#
# Author: Animesh Kumar Dubey

test_that("a full bucket allows a burst, then reports retry_after", {
  now <- 0
  limiter <- RateLimiter$new(3, 1, clock = function() now)
  expect_equal(vapply(1:3, function(i) limiter$try_acquire("k")$remaining, numeric(1)), c(2, 1, 0))
  expect_equal(limiter$try_acquire("k"), list(allowed = FALSE, retry_after_ms = 1000, remaining = 0))
  now <- 250
  expect_equal(limiter$try_acquire("k")$retry_after_ms, 750)
  now <- 1000
  expect_true(limiter$try_acquire("k")$allowed)
})

test_that("api keys are independent", {
  limiter <- RateLimiter$new(1, 1)
  expect_true(limiter$try_acquire("a")$allowed)
  expect_false(limiter$try_acquire("a")$allowed)
  expect_true(limiter$try_acquire("b")$allowed)
})

test_that("refill is capped at capacity", {
  now <- 0
  limiter <- RateLimiter$new(2, 10, clock = function() now)
  limiter$try_acquire("k")
  limiter$try_acquire("k")
  now <- 10000
  expect_equal(limiter$try_acquire("k")$remaining, 1)
  expect_equal(limiter$try_acquire("k")$remaining, 0)
  expect_false(limiter$try_acquire("k")$allowed)
})

test_that("retry_after rounds up to the next millisecond", {
  limiter <- RateLimiter$new(1, 3)
  limiter$try_acquire("k")
  expect_equal(limiter$try_acquire("k")$retry_after_ms, 334)
})

test_that("an override raises a new key and only clamps an existing one", {
  now <- 0
  limiter <- RateLimiter$new(2, 1, clock = function() now)
  limiter$set_override("partner", 5, 5)
  expect_equal(limiter$try_acquire("partner")$remaining, 4)
  expect_equal(limiter$limits("partner"), list(capacity = 5, refill_per_second = 5))
  limiter$try_acquire("big") # 1 token left
  now <- 1000 # the old rate refills to 2 before the clamp
  limiter$set_override("big", 1, 1)
  expect_equal(limiter$try_acquire("big")$remaining, 0)
  expect_false(limiter$try_acquire("big")$allowed)
})

test_that("invalid limits and empty keys are errors", {
  expect_error(RateLimiter$new(0, 1), "must be >= 1")
  expect_error(RateLimiter$new(1, 0), "must be >= 1")
  limiter <- RateLimiter$new(1, 1)
  expect_error(limiter$try_acquire(""), "non-empty")
  expect_error(limiter$set_override("", 1, 1), "non-empty")
  expect_error(limiter$set_override("k", 0, 1), "must be >= 1")
})
