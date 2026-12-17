# Canary Release pattern: a new version gets a growing share of users and is
# rolled back automatically when it fails too often.
#
# Users are split by stable_bucket() of their id: a user is on the canary when
# their bucket is below the current percentage. Buckets never change, so a
# user keeps their version from request to request, and a user who saw the
# canary at 5 % still sees it at 25 % (the canary group only grows).
#
# The percentage moves through CANARY_STAGES (1, 5, 25, 50, 100) with
# promote(). Each stage starts fresh metrics; when the canary's error rate in
# the stage exceeds threshold_per_mille (and at least min_requests were seen)
# the release rolls back to 0 % by itself. The rate is compared without
# division: errors * 1000 > threshold * requests.
#
# Stable hashing (also used by featureflags.R) is FNV-1a 32-bit over the
# UTF-8 bytes, mod 2^32. R has no unsigned 32-bit integers, so the hash is a
# double, and two traps are avoided:
#   * h * 16777619 can reach 2^56, past the 2^53 doubles hold exactly, so
#     the prime is split as 2^24 + 403;
#   * bitwXor() only takes values below 2^31, so only the low byte (the only
#     one a byte can change) is XORed.
#
# Author: Animesh Kumar Dubey

#' FNV-1a 32-bit hash of the UTF-8 bytes of `text`.
#'
#' @param text A single string.
#' @return The hash as a double in 0..4294967295.
#' @examples
#' fnv1a32("a") # 3826002220
fnv1a32 <- function(text) {
  stopifnot(is.character(text), length(text) == 1)
  h <- 2166136261
  for (b in as.integer(charToRaw(enc2utf8(text)))) {
    low <- h %% 256
    h <- h - low + bitwXor(as.integer(low), b)
    # (h * (2^24 + 403)) mod 2^32 with every intermediate below 2^53:
    # h * 2^24 mod 2^32 only keeps h's low byte, and h * 403 < 2^41.
    h <- ((h %% 256) * 16777216 + h * 403) %% 4294967296
  }
  h
}

#' Bucket 0..99 of `key`: fnv1a32(key) mod 100.
#'
#' @param key A single string.
#' @return Integer.
stable_bucket <- function(key) as.integer(fnv1a32(key) %% 100)

#' The canary percentages, in order.
CANARY_STAGES <- c(1L, 5L, 25L, 50L, 100L)
#' Version names.
STABLE <- "stable"
#' @rdname STABLE
CANARY <- "canary"
#' Lifecycle of one release (values match the fixtures).
CanaryState <- list(PENDING = "PENDING", RUNNING = "RUNNING", COMPLETE = "COMPLETE",
                    ROLLED_BACK = "ROLLED_BACK")

#' Signal a canary_error (bad settings, unknown version, forbidden step).
#' @param ... Message parts, pasted together.
canary_error <- function(...) {
  stop(errorCondition(paste0(...), class = "canary_error"))
}

#' Routes users between `stable` and `canary` and watches the canary.
#'
#' @examples
#' r <- CanaryRelease$new(function(q) http_response(200L, "v1"),
#'                        function(q) http_response(500L, "v2"), 100)
#' r$promote()        # 1
#' r$record(CANARY, FALSE)
#' r$state()          # "ROLLED_BACK"
CanaryRelease <- R6::R6Class(
  "CanaryRelease",
  public = list(
    #' @description Create a PENDING release at 0 %.
    #' @param stable function(request) -> http_response(): the current version.
    #' @param canary function(request) -> http_response(): the new version.
    #' @param threshold_per_mille Highest tolerated canary error rate,
    #'   0..1000 (50 = 5 %).
    #' @param min_requests Canary requests needed in a stage before the rate
    #'   is judged (>= 1).
    initialize = function(stable, canary, threshold_per_mille, min_requests = 1L) {
      if (!is.function(stable) || !is.function(canary)) stop("stable and canary must be functions")
      if (!(threshold_per_mille >= 0 && threshold_per_mille <= 1000)) {
        canary_error("threshold_per_mille must be in 0..1000")
      }
      if (!(min_requests >= 1)) canary_error("min_requests must be >= 1")
      private$handlers <- list(stable = stable, canary = canary)
      private$threshold <- threshold_per_mille
      private$min_requests <- min_requests
      private$totals <- list(stable = c(0, 0), canary = c(0, 0))
      private$stage <- c(0, 0)
    },

    #' @description Share of users (0..100) routed to the canary.
    #' @return Integer.
    percent = function() private$pct,

    #' @description Where the release is in its lifecycle.
    #' @return One of the CanaryState strings.
    state = function() private$current,

    #' @description Move to the next stage; stage metrics start again. Errors
    #'   from COMPLETE or ROLLED_BACK.
    #' @return The new percentage.
    promote = function() {
      if (private$current %in% c(CanaryState$COMPLETE, CanaryState$ROLLED_BACK)) {
        canary_error("cannot promote a release that is ", private$current)
      }
      private$pct <- CANARY_STAGES[CANARY_STAGES > private$pct][[1]]
      private$current <- if (private$pct == 100L) CanaryState$COMPLETE else CanaryState$RUNNING
      private$stage <- c(0, 0)
      private$pct
    },

    #' @description Send everybody back to stable. Errors if already rolled back.
    #' @return NULL, invisibly.
    rollback = function() {
      if (identical(private$current, CanaryState$ROLLED_BACK)) canary_error("already rolled back")
      private$pct <- 0L
      private$current <- CanaryState$ROLLED_BACK
      invisible(NULL)
    },

    #' @description Which version this user gets at the current percentage.
    #' @param user_id User id.
    #' @return CANARY or STABLE.
    route = function(user_id) if (stable_bucket(user_id) < private$pct) CANARY else STABLE,

    #' @description Count one outcome; may roll the release back. Errors for
    #'   an unknown version.
    #' @param version STABLE or CANARY.
    #' @param ok TRUE for success.
    #' @return NULL, invisibly.
    record = function(version, ok) {
      private$check_version(version)
      failed <- if (isTRUE(ok)) 0 else 1
      private$totals[[version]] <- private$totals[[version]] + c(1, failed)
      if (version != CANARY) return(invisible(NULL)) # stable errors are not the canary's fault
      private$stage <- private$stage + c(1, failed)
      requests <- private$stage[[1]]
      errors <- private$stage[[2]]
      # Counts are doubles, so errors * 1000 cannot overflow an R integer.
      # Only a running release is judged: at 100 % the canary *is* stable.
      if (identical(private$current, CanaryState$RUNNING) && requests >= private$min_requests &&
          errors * 1000 > private$threshold * requests) {
        self$rollback()
      }
      invisible(NULL)
    },

    #' @description Route the user, call that version, record the outcome
    #'   (status < 500 is success; an error is a failure answered with 502).
    #' @param user_id User id.
    #' @param request Request list.
    #' @return http_response() list.
    serve = function(user_id, request) {
      version <- self$route(user_id)
      response <- tryCatch(private$handlers[[version]](request),
                           error = function(e) http_response(502L, paste0(version, " error: ", conditionMessage(e))))
      self$record(version, response$status < 500)
      response
    },

    #' @description Cumulative metrics of `version`. Errors for an unknown version.
    #' @param version STABLE or CANARY.
    #' @return list(requests, errors).
    metrics = function(version) {
      private$check_version(version)
      list(requests = private$totals[[version]][[1]], errors = private$totals[[version]][[2]])
    },

    #' @description The canary's metrics in the current stage (what the
    #'   rollback rule looks at).
    #' @return list(requests, errors).
    stage_metrics = function() list(requests = private$stage[[1]], errors = private$stage[[2]])
  ),
  private = list(
    handlers = NULL, threshold = NULL, min_requests = NULL, pct = 0L,
    current = "PENDING", totals = NULL, stage = NULL,

    check_version = function(version) {
      if (!(is.character(version) && length(version) == 1 && version %in% c(STABLE, CANARY))) {
        canary_error("unknown version ", version)
      }
    }
  )
)
