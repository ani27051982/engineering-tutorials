# Rate Limiter pattern: a token bucket per API key at the edge of a service.
#
# Every API key has its own bucket holding up to `capacity` tokens; a request
# takes one token and tokens flow back at `refill_per_second`. A full bucket
# allows a burst of `capacity` requests, then the client gets the steady rate.
#
# All maths is in whole numbers. The bucket holds milli-tokens (1 token =
# 1000), and `refill_per_second` tokens per second is exactly
# `refill_per_second` milli-tokens per millisecond, so refilling needs no
# division and never loses a fraction between requests:
#
#   refill:  milli = min(capacity * 1000, milli + elapsed_ms * refill_per_second)
#   allow:   milli >= 1000 -> take 1000
#   reject:  retry_after_ms = ceiling((1000 - milli) / refill_per_second)
#
# R stores these numbers as doubles, which hold every integer up to 2^53
# exactly, so nothing is rounded for any realistic limit. Time comes from an
# injected clock function (ms). Behaviour matches
# fixtures/regression/ratelimiter.json.
#
# Author: Animesh Kumar Dubey

#' Milli-tokens per token.
RATE_LIMITER_MILLI <- 1000

# The largest capacity or refill rate whose milli-tokens stay below 2^53.
RATE_LIMITER_MAX_LIMIT <- 2^53 %/% RATE_LIMITER_MILLI

#' One token bucket per API key, with optional per-key limits.
#'
#' @examples
#' now <- 0
#' limiter <- RateLimiter$new(capacity = 2, refill_per_second = 1, clock = function() now)
#' limiter$try_acquire("key-a")$allowed   # TRUE
RateLimiter <- R6::R6Class(
  "RateLimiter",
  public = list(
    #' @description Create a limiter.
    #' @param capacity Tokens a bucket holds (>= 1).
    #' @param refill_per_second Tokens added per second (>= 1).
    #' @param clock function() returning the current time in ms.
    initialize = function(capacity, refill_per_second, clock = function() 0) {
      private$defaults <- private$validate(capacity, refill_per_second)
      private$clock <- clock
    },

    #' @description Take one token from `api_key`'s bucket if it has one.
    #' @param api_key Non-empty string.
    #' @return list(allowed, retry_after_ms, remaining): `retry_after_ms` is 0
    #'   when allowed, otherwise the wait until one token is there (rounded
    #'   up, so waiting exactly that long succeeds); `remaining` is the whole
    #'   tokens left (0 when rejected).
    try_acquire = function(api_key) {
      private$check_key(api_key)
      rate <- private$limits_for(api_key)$refill_per_second
      milli <- private$refill(api_key)
      if (milli >= RATE_LIMITER_MILLI) {
        milli <- milli - RATE_LIMITER_MILLI
        private$buckets[[api_key]]$milli <- milli
        return(list(allowed = TRUE, retry_after_ms = 0, remaining = milli %/% RATE_LIMITER_MILLI))
      }
      # Round up: a floor would send the client back 1 ms too early.
      deficit <- RATE_LIMITER_MILLI - milli
      list(allowed = FALSE, retry_after_ms = (deficit + rate - 1) %/% rate, remaining = 0)
    },

    #' @description Give `api_key` its own limits from now on. An existing
    #'   bucket is first refilled up to now at the OLD rate, then clamped to
    #'   the new capacity: an override never hands out free tokens.
    #' @param api_key Non-empty string.
    #' @param capacity Tokens (>= 1).
    #' @param refill_per_second Tokens per second (>= 1).
    #' @return NULL, invisibly.
    set_override = function(api_key, capacity, refill_per_second) {
      private$check_key(api_key)
      limits <- private$validate(capacity, refill_per_second)
      if (!is.null(private$buckets[[api_key]])) {
        milli <- private$refill(api_key) # settle the old rate first
        private$buckets[[api_key]]$milli <- min(milli, capacity * RATE_LIMITER_MILLI)
      }
      private$overrides[[api_key]] <- limits
      invisible(NULL)
    },

    #' @description The limits that apply to `api_key`.
    #' @param api_key String.
    #' @return list(capacity, refill_per_second).
    limits = function(api_key) private$limits_for(api_key)
  ),
  private = list(
    clock = NULL,
    defaults = NULL,
    overrides = list(),
    buckets = list(),

    validate = function(capacity, refill_per_second) {
      if (min(capacity, refill_per_second) < 1 || max(capacity, refill_per_second) > RATE_LIMITER_MAX_LIMIT) {
        stop(sprintf("capacity and refill_per_second must be >= 1 and <= %.0f", RATE_LIMITER_MAX_LIMIT))
      }
      list(capacity = capacity, refill_per_second = refill_per_second)
    },

    check_key = function(api_key) {
      if (!is.character(api_key) || length(api_key) != 1 || !nzchar(api_key)) {
        stop("api_key must be a non-empty string")
      }
    },

    limits_for = function(api_key) {
      override <- private$overrides[[api_key]]
      if (is.null(override)) private$defaults else override
    },

    # Create the key's bucket full on first use, refill it up to now and
    # return its milli-tokens.
    refill = function(api_key) {
      limits <- private$limits_for(api_key)
      now <- private$clock()
      bucket <- private$buckets[[api_key]]
      if (is.null(bucket)) {
        bucket <- list(milli = limits$capacity * RATE_LIMITER_MILLI, last = now)
      }
      elapsed <- now - bucket$last
      # A clock that went backwards adds nothing and does not move `last`
      # back (which would refill the same interval twice).
      if (elapsed > 0) {
        bucket$milli <- min(limits$capacity * RATE_LIMITER_MILLI,
                            bucket$milli + elapsed * limits$refill_per_second)
        bucket$last <- now
      }
      private$buckets[[api_key]] <- bucket
      bucket$milli
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Rate Limiter lesson: runs only when this file is executed.
#'
#' Spends and refills per-API-key token buckets on a fake clock, gives one key
#' a higher limit with an override, and shows retry-after when a key runs dry.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/ratelimiter/ratelimiter.R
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

  cat("== Rate Limiter ==\n")
  now <- 0
  limiter <- RateLimiter$new(capacity = 3, refill_per_second = 1, clock = function() now)
  ask <- function(key) {
    r <- limiter$try_acquire(key)
    if (r$allowed) sprintf("allowed (remaining %d)", r$remaining) else sprintf("denied (retry after %d ms)", r$retry_after_ms)
  }
  show("t=0 alice x4", vapply(1:4, function(i) ask("alice"), ""))
  # Each key has its own bucket: bob is unaffected by alice's burst.
  show("t=0 bob", ask("bob"))
  now <- 400
  show("t=400 ms alice", ask("alice"))
  now <- 1000
  show("t=1000 ms alice (one token refilled)", ask("alice"))
  limiter$set_override("partner", capacity = 10, refill_per_second = 5)
  show("set_override('partner', 10, 5); limits('partner') capacity / refill", unlist(limiter$limits("partner")))
  show("t=1000 partner x10, allowed count", sum(vapply(1:10, function(i) limiter$try_acquire("partner")$allowed, TRUE)))
  # Edge case: idle time never fills a bucket beyond its capacity.
  now <- 60000
  show("t=60 s alice x4 (capacity 3)", vapply(1:4, function(i) ask("alice"), ""))
  show("try_acquire('')", attempt(limiter$try_acquire("")))
  show("RateLimiter$new(capacity = 0, ...)", attempt(RateLimiter$new(0, 1)))
})
