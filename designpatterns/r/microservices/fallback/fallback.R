# Fallback pattern: graceful degradation.
#
# When a dependency fails, answer with something worse but useful instead of
# an error. A recommendations service tries, in order:
#
#   primary (the engine)  --fails--> last known good value for this key ("cache")
#                         --miss---> static default, e.g. bestsellers ("default")
#                         --fails--> condition `no_fallback_left_error`
#
# Every success of the primary refreshes the cache for that key. Failures never
# touch the cache, and the default is NOT cached: caching it would hide the
# user's real last good value on later failures. Every answer carries its
# source ("primary", "cache" or "default") so callers and dashboards can see
# when the service is degraded. Behaviour matches
# fixtures/regression/fallback.json.
#
# Author: Animesh Kumar Dubey

#' Signal that no step of the chain could answer.
#' @param key The key that was asked for.
#' @param failures Named character vector: step -> reason, in chain order.
no_fallback_left_error <- function(key, failures) {
  detail <- paste(sprintf("%s: %s", names(failures), failures), collapse = "; ")
  stop(errorCondition(sprintf("no fallback left for '%s' (%s)", key, detail),
                      class = "no_fallback_left_error", key = key, failures = failures))
}

#' primary -> last known good (per key) -> static default.
#'
#' @examples
#' chain <- FallbackChain$new(function(user) stop("engine down"), function() "bestsellers")
#' chain$get("u1")   # list(value = "bestsellers", source = "default")
FallbackChain <- R6::R6Class(
  "FallbackChain",
  public = list(
    #' @description Create a chain.
    #' @param primary function(key) returning a value; may fail.
    #' @param default_supplier function() returning the static default (may
    #'   fail too), or NULL for no default.
    initialize = function(primary, default_supplier = NULL) {
      stopifnot(is.function(primary), is.null(default_supplier) || is.function(default_supplier))
      private$primary <- primary
      private$default_supplier <- default_supplier
      private$cache <- new.env(parent = emptyenv())
    },

    #' @description The best value available for `key`.
    #' @param key String.
    #' @return list(value, source) with source "primary", "cache" or
    #'   "default". Signals `no_fallback_left_error` when nothing is left.
    get = function(key) {
      failures <- character(0)
      outcome <- tryCatch(list(ok = TRUE, value = private$primary(key)),
                          error = function(e) list(ok = FALSE, reason = conditionMessage(e)))
      if (outcome$ok) {
        assign(key, outcome$value, envir = private$cache)
        return(list(value = outcome$value, source = "primary"))
      }
      failures["primary"] <- outcome$reason
      if (exists(key, envir = private$cache, inherits = FALSE)) {
        return(list(value = get(key, envir = private$cache), source = "cache"))
      }
      failures["cache"] <- "no cached value"
      if (is.null(private$default_supplier)) {
        failures["default"] <- "no default configured"
      } else {
        # Deliberately not cached: see the header comment.
        outcome <- tryCatch(list(ok = TRUE, value = private$default_supplier()),
                            error = function(e) list(ok = FALSE, reason = conditionMessage(e)))
        if (outcome$ok) return(list(value = outcome$value, source = "default"))
        failures["default"] <- outcome$reason
      }
      no_fallback_left_error(key, failures)
    },

    #' @description The last known good value for `key`, or NULL.
    #' @param key String.
    #' @return The cached value or NULL.
    cached = function(key) {
      if (exists(key, envir = private$cache, inherits = FALSE)) get(key, envir = private$cache) else NULL
    }
  ),
  private = list(primary = NULL, default_supplier = NULL, cache = NULL)
)
