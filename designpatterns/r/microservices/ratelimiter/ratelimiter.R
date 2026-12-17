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
      if (capacity < 1 || refill_per_second < 1) {
        stop("capacity and refill_per_second must be >= 1")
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
