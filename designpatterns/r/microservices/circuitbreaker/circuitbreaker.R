# Circuit Breaker pattern: stop calling a failing dependency for a while so
# it can recover and so callers fail fast instead of waiting on timeouts.
#
#   CLOSED    calls pass through; consecutive failures are counted. Reaching
#             failure_threshold trips the breaker -> OPEN. A success resets
#             the count to zero.
#   OPEN      calls are rejected immediately (no backend call) until
#             reset_timeout_ms has elapsed since the breaker opened.
#   HALF_OPEN the first call after the timeout is a trial: success -> CLOSED,
#             failure -> OPEN again with a fresh timeout.
#
# Time comes from an injected clock function so tests never sleep.
# The OPEN -> HALF_OPEN move happens lazily on the next call(), exactly as in
# tools/generate_fixtures.py; state() therefore reports OPEN until then.
#
# Author: Animesh Kumar Dubey

#' Circuit breaker with an injected clock.
#'
#' @examples
#' now <- 0
#' cb <- CircuitBreaker$new(failure_threshold = 2, reset_timeout_ms = 100, clock = function() now)
#' cb$call(function() "ok")
CircuitBreaker <- R6::R6Class(
  "CircuitBreaker",
  public = list(
    #' @description Create a breaker in state CLOSED.
    #' @param failure_threshold Consecutive failures that trip it (>= 1).
    #' @param reset_timeout_ms How long to stay OPEN before a trial call.
    #' @param clock function() returning the current time in ms.
    initialize = function(failure_threshold = 5, reset_timeout_ms = 30000, clock = function() 0) {
      if (failure_threshold < 1) stop("failure_threshold must be >= 1")
      if (reset_timeout_ms < 0) stop("reset_timeout_ms must be >= 0")
      private$threshold <- failure_threshold
      private$timeout <- reset_timeout_ms
      private$clock <- clock
    },

    #' @description Run `fn` through the breaker.
    #' @param fn Zero-argument function; an error counts as a failure.
    #' @return Whatever `fn` returns. Re-raises `fn`'s error after recording
    #'   it. When OPEN, errors with class `circuit_open_error` (field
    #'   `status = 503L`) without calling `fn`.
    call = function(fn) {
      now <- private$clock()
      if (private$current == "OPEN") {
        if (now - private$opened_at >= private$timeout) {
          private$current <- "HALF_OPEN"
        } else {
          stop(errorCondition("circuit breaker is OPEN; call rejected",
                              class = "circuit_open_error", status = 503L))
        }
      }
      tryCatch(
        {
          result <- fn()
          private$failures <- 0L
          private$current <- "CLOSED"
          result
        },
        error = function(e) {
          if (private$current == "HALF_OPEN") {
            private$trip() # trial failed: back to OPEN, fresh timeout
          } else {
            private$failures <- private$failures + 1L
            if (private$failures >= private$threshold) private$trip()
          }
          stop(e) # the caller still sees the real error
        }
      )
    },

    #' @description Current state: "CLOSED", "OPEN" or "HALF_OPEN".
    #' @return String.
    state = function() private$current,

    #' @description Consecutive failures counted while CLOSED.
    #' @return Integer.
    failure_count = function() private$failures
  ),
  private = list(
    threshold = 5,
    timeout = 30000,
    clock = NULL,
    current = "CLOSED",
    failures = 0L,
    opened_at = 0,
    # Move to OPEN and start the reset timeout now, when the failure is known:
    # the call itself may have taken seconds.
    trip = function() {
      private$current <- "OPEN"
      private$opened_at <- private$clock()
      private$failures <- 0L
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Circuit Breaker lesson: runs only when this file is executed.
#'
#' Drives a CircuitBreaker with a fake clock through CLOSED -> OPEN ->
#' HALF_OPEN -> CLOSED (and a failed trial that re-opens it).
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/circuitbreaker/circuitbreaker.R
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

  cat("== Circuit Breaker ==\n")
  now <- 0
  breaker <- CircuitBreaker$new(failure_threshold = 2, reset_timeout_ms = 1000, clock = function() now)
  healthy <- function() "ok"
  broken <- function() stop("backend down")
  step <- function(label, fn) {
    result <- attempt(breaker$call(fn))
    show(sprintf("t=%d %s", now, label), sprintf("%s (state %s)", result, breaker$state()))
  }
  step("call(healthy)", healthy)
  step("call(broken)", broken)
  step("call(broken) again (threshold 2 reached)", broken)
  # While OPEN, calls fail fast without touching the backend.
  now <- 500
  step("call(healthy) while OPEN", healthy)
  # After the reset timeout one trial call is let through (HALF_OPEN).
  now <- 1000
  step("call(broken) as the trial", broken)
  now <- 2000
  step("call(healthy) as the next trial", healthy)
  show("failure_count()", breaker$failure_count())
  show("CircuitBreaker$new(failure_threshold = 0)", attempt(CircuitBreaker$new(failure_threshold = 0)))
})
