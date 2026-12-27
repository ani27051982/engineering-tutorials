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
  if (policy$base_delay_ms == 0) return(0) # 0 * Inf would be NaN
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

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Retry lesson: runs only when this file is executed.
#'
#' Retries a flaky call with capped exponential backoff, using a recording
#' sleeper instead of real sleeps, then shows giving up and a non-retryable error.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/retry/retry.R
#'
#' load_all.R, run_tests.R, source() and sys.source() all evaluate this file
#' inside a function call, so sys.nframe() is above 0 there and the block is
#' skipped; only `Rscript <file>` runs it at the top level (frame 0). The demo
#' lives in local(), so it adds no top-level names.
if (sys.nframe() == 0L) local({
  # Walk up from this script's own path to the folder holding load_all.R,
  # then load every lesson into this local scope (some lessons reuse helpers
  # from others, e.g. http_response() from apigateway.R).
  script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
  dir <- if (length(script)) dirname(normalizePath(sub("^--file=", "", script[[1]]))) else getwd()
  while (!file.exists(file.path(dir, "load_all.R"))) {
    if (dirname(dir) == dir) stop("load_all.R not found above this script")
    dir <- dirname(dir)
  }
  source(file.path(dir, "load_all.R"), local = environment())
  # Print one "step -> result" line; catch an error and print it instead.
  show <- function(step, value) {
    text <- vapply(as.list(value), function(v) paste(format(v, scientific = FALSE, trim = TRUE), collapse = " "), "")
    cat(step, " -> ", if (length(text)) paste(text, collapse = ", ") else "(none)", "\n", sep = "")
  }
  attempt <- function(expr) tryCatch(expr, error = function(e) paste("error:", conditionMessage(e)))

  cat("== Retry ==\n")
  policy <- retry_policy(max_attempts = 4, base_delay_ms = 100, multiplier = 2, max_delay_ms = 250)
  show("backoff_delay_ms for failures 1..4 (capped at 250)", vapply(1:4, function(i) backoff_delay_ms(policy, i), 0))
  slept <- numeric()
  record_sleep <- function(ms) slept <<- c(slept, ms) # no real waiting in the demo
  calls <- 0
  flaky <- function() {
    calls <<- calls + 1
    if (calls < 3) stop(sprintf("timeout #%d", calls))
    "200 OK"
  }
  show("with_retry(flaky: fails twice)", with_retry(policy, flaky, sleep = record_sleep))
  show("calls made", calls)
  show("ms slept between attempts", slept)
  slept <- numeric()
  show("with_retry(always failing)", attempt(with_retry(policy, function() stop("refused"), sleep = record_sleep)))
  show("slept ms between the 4 attempts", slept)
  # retry_on decides which errors are worth retrying: a 400 is not.
  calls <- 0
  bad_request <- function() { calls <<- calls + 1; stop(errorCondition("400 bad request", class = "client_error")) }
  show("with_retry(400, retry_on = not client_error)",
       attempt(with_retry(policy, bad_request, sleep = record_sleep, retry_on = function(e) !inherits(e, "client_error"))))
  show("calls made for the 400", calls)
  show("retry_policy(max_attempts = 0)", attempt(retry_policy(max_attempts = 0)))
})
