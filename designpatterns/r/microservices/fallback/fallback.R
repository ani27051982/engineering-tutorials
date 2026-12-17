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

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Fallback lesson: runs only when this file is executed.
#'
#' Reads prices through a FallbackChain: primary service, then the last known
#' good value, then a static default, and finally an error when all are gone.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/fallback/fallback.R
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

  cat("== Fallback ==\n")
  service_up <- TRUE
  prices <- list(widget = 1299)
  primary <- function(key) {
    if (!service_up) stop("pricing service timeout")
    if (is.null(prices[[key]])) stop(sprintf("no price for %s", key))
    prices[[key]]
  }
  chain <- FallbackChain$new(primary, default_supplier = function() 999)
  fmt <- function(r) sprintf("%s from %s", format(r$value), r$source)
  show("get('widget') with the service up", fmt(chain$get("widget")))
  service_up <- FALSE
  # The last good answer is served while the primary is down.
  show("get('widget') with the service down", fmt(chain$get("widget")))
  show("get('gadget') with the service down (never cached)", fmt(chain$get("gadget")))
  show("cached('gadget') (defaults are not cached)", is.null(chain$cached("gadget")))
  no_default <- FallbackChain$new(primary)
  show("no default configured: get('gadget')", attempt(no_default$get("gadget")))
  show("FallbackChain$new('not a function')", attempt(FallbackChain$new("not a function")))
})
