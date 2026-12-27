# Timeout pattern: per-call timeouts and request deadlines.
#
# A caller that waits forever for a slow dependency becomes slow itself.
#
# * TimeLimiter: one call gets at most `timeout_ms`. If the downstream answers
#   late anyway, the late answer is discarded (condition `call_timeout_error`).
#   That check comes after the call and cannot stop it: a downstream that
#   ignores its timeout still keeps the caller waiting.
# * Deadline: a whole request has a budget (say 1000 ms). Every downstream
#   call gets only what is LEFT of it, optionally less through a per-call
#   timeout, and once the budget is spent no further call is made at all
#   (condition `deadline_exceeded_error`).
#
#   budget 1000:  pricing 600 ok -> 400 left
#                 inventory gets 400, needs 700 -> timeout at 1000 -> 0 left
#                 reviews: skipped (deadline exceeded), never called
#
# SimulatedDownstream stands in for a network call: it takes a known time on a
# ManualClock, so everything is deterministic. Behaviour matches
# fixtures/regression/timeout.json.
#
# Author: Animesh Kumar Dubey

#' Signal that a call did not finish within its timeout.
#' @param timeout_ms The timeout the call had.
call_timeout_error <- function(timeout_ms) {
  stop(errorCondition(sprintf("call did not finish within %s ms", format(timeout_ms)),
                      class = "call_timeout_error", timeout_ms = timeout_ms))
}

#' Signal that no budget was left, so the call was not made.
deadline_exceeded_error <- function() {
  stop(errorCondition("request deadline exceeded", class = "deadline_exceeded_error"))
}

#' A millisecond clock moved by hand, for simulations and tests.
#'
#' Pass `clock$now` wherever a `function()` clock is expected.
#'
#' @examples
#' clock <- ManualClock$new()
#' clock$advance(250)
#' clock$now()   # 250
ManualClock <- R6::R6Class(
  "ManualClock",
  public = list(
    #' @description Start at `start_ms`.
    #' @param start_ms Initial time.
    initialize = function(start_ms = 0) private$t <- start_ms,
    #' @description The current time in ms.
    #' @return Number.
    now = function() private$t,
    #' @description Move time forward.
    #' @param ms Milliseconds (>= 0).
    #' @return NULL, invisibly.
    advance = function(ms) {
      private$t <- private$t + ms
      invisible(NULL)
    },
    #' @description Jump to an absolute time.
    #' @param ms New time.
    #' @return NULL, invisibly.
    set = function(ms) {
      private$t <- ms
      invisible(NULL)
    }
  ),
  private = list(t = 0)
)

#' In-process stand-in for a network call that takes `duration_ms`.
#'
#' Called with a timeout it answers `value` after `duration_ms`, or, if that
#' is longer than the timeout, moves the clock by the timeout only (the caller
#' stopped waiting) and signals `call_timeout_error`.
SimulatedDownstream <- R6::R6Class(
  "SimulatedDownstream",
  public = list(
    #' @description Create the downstream.
    #' @param clock A ManualClock.
    #' @param duration_ms How long the call takes (>= 0).
    #' @param value What it answers.
    initialize = function(clock, duration_ms, value) {
      if (duration_ms < 0) stop("duration_ms must be >= 0")
      private$clock <- clock
      private$duration <- duration_ms
      private$value <- value
    },

    #' @description Make the call.
    #' @param timeout_ms How long the caller waits.
    #' @return `value`, or signals `call_timeout_error`.
    call = function(timeout_ms) {
      if (private$duration > timeout_ms) {
        private$clock$advance(timeout_ms)
        call_timeout_error(timeout_ms)
      }
      private$clock$advance(private$duration)
      private$value
    },

    #' @description This downstream as a plain `function(timeout_ms)`.
    #' @return Function.
    as_function = function() function(timeout_ms) self$call(timeout_ms)
  ),
  private = list(clock = NULL, duration = 0, value = NULL)
)

#' Runs one downstream call with a timeout and enforces it afterwards.
#'
#' @examples
#' clock <- ManualClock$new()
#' limiter <- TimeLimiter$new(clock$now)
#' limiter$call(100, SimulatedDownstream$new(clock, 40, "ok")$as_function())
TimeLimiter <- R6::R6Class(
  "TimeLimiter",
  public = list(
    #' @description Create a limiter.
    #' @param clock function() returning the current time in ms.
    initialize = function(clock) private$clock <- clock,

    #' @description Run `downstream(timeout_ms)`. Finishing exactly at the
    #'   timeout is in time; a downstream that returns after it broke its
    #'   promise, so its answer is discarded.
    #' @param timeout_ms Timeout (>= 1).
    #' @param downstream function(timeout_ms) returning a value.
    #' @return The downstream's value; signals `call_timeout_error` when late.
    call = function(timeout_ms, downstream) {
      if (timeout_ms < 1) stop("timeout_ms must be >= 1")
      started <- private$clock()
      value <- downstream(timeout_ms)
      elapsed <- private$clock() - started
      if (elapsed > timeout_ms) call_timeout_error(timeout_ms)
      value
    }
  ),
  private = list(clock = NULL)
)

#' A request budget that starts when it is created.
#'
#' @examples
#' clock <- ManualClock$new()
#' deadline <- Deadline$new(clock$now, 1000)
#' deadline$call(SimulatedDownstream$new(clock, 600, "price")$as_function())
#' deadline$remaining_ms()   # 400
Deadline <- R6::R6Class(
  "Deadline",
  public = list(
    #' @description Start a budget now.
    #' @param clock function() returning the current time in ms.
    #' @param budget_ms Budget (>= 0).
    initialize = function(clock, budget_ms) {
      if (budget_ms < 0) stop("budget_ms must be >= 0")
      private$clock <- clock
      private$expires_at <- clock() + budget_ms
    },

    #' @description The budget left, never below 0.
    #' @return Number.
    remaining_ms = function() max(0, private$expires_at - private$clock()),

    #' @description TRUE when nothing is left.
    #' @return Logical.
    is_expired = function() self$remaining_ms() == 0,

    #' @description Call `downstream` with min(remaining, timeout_ms) (just
    #'   the remaining budget when `timeout_ms` is NULL). A timed-out call
    #'   does not end the request by itself; the request stops making calls
    #'   once the budget is spent.
    #' @param downstream function(timeout_ms) returning a value.
    #' @param timeout_ms Optional per-call timeout (>= 1).
    #' @return The downstream's value. Signals `deadline_exceeded_error`
    #'   without calling when no budget is left, `call_timeout_error` when the
    #'   call was late.
    call = function(downstream, timeout_ms = NULL) {
      if (!is.null(timeout_ms) && timeout_ms < 1) stop("timeout_ms must be >= 1")
      remaining <- self$remaining_ms()
      if (remaining == 0) deadline_exceeded_error()
      limit <- if (is.null(timeout_ms)) remaining else min(remaining, timeout_ms)
      TimeLimiter$new(private$clock)$call(limit, downstream)
    }
  ),
  private = list(clock = NULL, expires_at = 0)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Timeout lesson: runs only when this file is executed.
#'
#' Bounds calls to simulated downstreams with a TimeLimiter on a ManualClock and
#' propagates one request Deadline across several calls until it runs out.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/timeout/timeout.R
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

  cat("== Timeout ==\n")
  clock <- ManualClock$new()
  now <- function() clock$now()
  fast <- SimulatedDownstream$new(clock, duration_ms = 80, value = "inventory: 12")
  slow <- SimulatedDownstream$new(clock, duration_ms = 900, value = "recommendations")
  limiter <- TimeLimiter$new(now)
  show("limiter$call(200, fast)", limiter$call(200, fast$as_function()))
  show("clock now (ms)", clock$now())
  # The slow call is cut off at the timeout, so the caller waits 200 ms, not 900.
  show("limiter$call(200, slow)", attempt(limiter$call(200, slow$as_function())))
  show("clock now (ms)", clock$now())
  # A deadline is one budget for the whole request; each hop gets what is left.
  clock$set(0)
  deadline <- Deadline$new(now, budget_ms = 300)
  show("deadline 300 ms: call(fast)", deadline$call(fast$as_function()))
  show("remaining_ms()", deadline$remaining_ms())
  show("call(fast, timeout_ms = 50) (per-call cap is tighter)", attempt(deadline$call(fast$as_function(), timeout_ms = 50)))
  show("call(slow) with the rest of the budget", attempt(deadline$call(slow$as_function())))
  show("is_expired() / remaining_ms()", list(deadline$is_expired(), deadline$remaining_ms()))
  show("call(fast) after expiry", attempt(deadline$call(fast$as_function())))
  show("limiter$call(0, fast)", attempt(limiter$call(0, fast$as_function())))
})
