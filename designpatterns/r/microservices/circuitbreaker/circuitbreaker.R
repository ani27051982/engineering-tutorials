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
            private$trip(now) # trial failed: back to OPEN, fresh timeout
          } else {
            private$failures <- private$failures + 1L
            if (private$failures >= private$threshold) private$trip(now)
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
    # Move to OPEN and start the reset timeout from `now`.
    trip = function(now) {
      private$current <- "OPEN"
      private$opened_at <- now
      private$failures <- 0L
    }
  )
)
