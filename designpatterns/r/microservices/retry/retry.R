# Retry with exponential backoff: re-run a failing call a few times, waiting
# longer before each new attempt, because many failures (a dropped
# connection, a busy server) are transient.
#
#   delay before attempt k+1 = min(base_delay_ms * multiplier^(k-1), max_delay_ms)
#   (k = 1 for the first failure), and there is NO sleep after the last attempt.
#
# Sleeping and jitter are injected functions so tests run instantly and
# deterministically (fixtures/regression/retry.json records the delays).
# Retrying is only safe for idempotent operations; see the README.
#
# Author: Animesh Kumar Dubey

#' Create a retry policy (an immutable configuration value).
#'
#' @param max_attempts Total attempts including the first (>= 1).
#' @param base_delay_ms Delay after the first failure.
#' @param multiplier Growth factor per failure (>= 1).
#' @param max_delay_ms Cap for any single delay.
#' @return An object of class `retry_policy`.
retry_policy <- function(max_attempts = 3, base_delay_ms = 100, multiplier = 2, max_delay_ms = 10000) {
  if (max_attempts < 1 || max_attempts != floor(max_attempts)) stop("max_attempts must be a whole number >= 1")
  if (base_delay_ms < 0) stop("base_delay_ms must be >= 0")
  if (multiplier < 1) stop("multiplier must be >= 1")
  if (max_delay_ms < base_delay_ms) stop("max_delay_ms must be >= base_delay_ms")
  structure(
    list(max_attempts = max_attempts, base_delay_ms = base_delay_ms,
         multiplier = multiplier, max_delay_ms = max_delay_ms),
    class = "retry_policy"
  )
}

#' Backoff delay after the `failure_index`-th failure (1-based), before jitter.
#'
#' `min()` with the cap is applied to a double, so a huge exponent becomes
#' Inf and is still capped correctly instead of overflowing.
#'
#' @param policy A retry_policy.
#' @param failure_index 1 for the first failure, 2 for the second, ...
#' @return Delay in ms.
backoff_delay_ms <- function(policy, failure_index) {
  min(policy$base_delay_ms * policy$multiplier^(failure_index - 1), policy$max_delay_ms)
}

#' Run `fn` with retries.
#'
#' @param policy A retry_policy.
#' @param fn Zero-argument function; it receives no arguments, any error is a
#'   failure.
#' @param sleep function(ms) that waits; default really sleeps.
#' @param jitter function(delay_ms) returning the delay to use; default is
#'   no jitter (identity). Use e.g. full jitter `function(d) runif(1, 0, d)`
#'   in production to avoid synchronised retry storms.
#' @param retry_on function(condition) -> TRUE if the error is worth
#'   retrying. Non-retryable errors are re-raised immediately, unchanged.
#' @return The value of `fn` on success. After the last attempt fails,
#'   errors with class `retry_exhausted_error`, carrying `attempts`,
#'   `last_error` and `status` (copied from the last error, may be NULL).
with_retry <- function(policy, fn,
                       sleep = function(ms) Sys.sleep(ms / 1000),
                       jitter = function(delay_ms) delay_ms,
                       retry_on = function(e) TRUE) {
  stopifnot(inherits(policy, "retry_policy"), is.function(fn))
  last_error <- NULL
  for (attempt in seq_len(policy$max_attempts)) {
    outcome <- tryCatch(list(ok = TRUE, value = fn()), error = function(e) list(ok = FALSE, error = e))
    if (outcome$ok) return(outcome$value)
    last_error <- outcome$error
    if (!retry_on(last_error)) stop(last_error)
    if (attempt < policy$max_attempts) sleep(jitter(backoff_delay_ms(policy, attempt)))
  }
  stop(errorCondition(
    sprintf("gave up after %d attempts: %s", policy$max_attempts, conditionMessage(last_error)),
    class = "retry_exhausted_error",
    attempts = policy$max_attempts, last_error = last_error, status = last_error$status
  ))
}
