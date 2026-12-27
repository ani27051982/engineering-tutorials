# Singleton pattern: one shared AppConfig per R process.
#
# R has no private constructors, so we protect AppConfig$new() with a secret
# token that only this file knows. Every caller goes through get_app_config(),
# which creates the instance lazily on first use and then hands back the very
# same object (R6 objects have reference semantics, so all callers share it).
#
# Thread safety: an R process runs R code on a single thread, so lazy creation
# cannot race. Parallel workers (parallel::mclapply, callr, future) run in
# *separate processes*; each of them gets its own singleton. A singleton is
# therefore "one per process", never "one per cluster".
#
# Author: Animesh Kumar Dubey

# Identity token: environments compare by identity with identical(), so no
# other code can forge this value even if it builds an identical-looking env.
.app_config_token <- new.env(parent = emptyenv())

# Module-level holder for the lazily created instance.
.app_config_state <- new.env(parent = emptyenv())
.app_config_state$instance <- NULL

#' Default configuration values used when the singleton is first created.
#'
#' @return A named list of settings.
#' @examples
#' default_app_config()$log_level
default_app_config <- function() {
  list(app_name = "tutorials", log_level = "INFO", max_connections = 10L)
}

#' Process-wide application configuration (Singleton).
#'
#' Do not call `AppConfig$new()` yourself: it fails on purpose. Use
#' [get_app_config()] which always returns the single shared instance.
#'
#' @field none All state is private; use the methods.
AppConfig <- R6::R6Class(
  "AppConfig",
  public = list(
    #' @description Internal constructor guarded by a secret token.
    #' @param token Must be the private construction token.
    #' @param defaults Named list of initial settings.
    initialize = function(token = NULL, defaults = list()) {
      if (!identical(token, .app_config_token)) {
        stop(errorCondition(
          "AppConfig is a singleton: call get_app_config() instead of AppConfig$new()",
          class = "singleton_construction_error"
        ))
      }
      private$values <- defaults
    },

    #' @description Read a setting.
    #' @param key Setting name (string).
    #' @param default Returned when the key is not set.
    #' @return The stored value or `default`.
    get = function(key, default = NULL) {
      if (!is.null(private$values[[key]])) private$values[[key]] else default
    },

    #' @description Store a setting. Visible to every holder of the singleton.
    #' @param key Setting name (non-empty string).
    #' @param value Any R value except NULL (use `unset()` to remove).
    #' @return The config, invisibly, so calls can be chained.
    set = function(key, value) {
      if (!is.character(key) || length(key) != 1 || !nzchar(key)) {
        stop("key must be a single non-empty string")
      }
      if (is.null(value)) stop("value must not be NULL; use unset() to remove a key")
      private$values[[key]] <- value
      invisible(self)
    },

    #' @description Remove a setting if present.
    #' @param key Setting name.
    #' @return The config, invisibly.
    unset = function(key) {
      private$values[[key]] <- NULL
      invisible(self)
    },

    #' @description Is a setting present?
    #' @param key Setting name.
    #' @return TRUE or FALSE.
    has = function(key) !is.null(private$values[[key]]),

    #' @description Names of all settings, sorted for stable output.
    #' @return Character vector.
    # radix = byte order, independent of the locale, like every other language.
    keys = function() sort(names(private$values), method = "radix")
  ),
  private = list(values = NULL)
)

#' Return the one shared AppConfig, creating it on first use (lazy).
#'
#' @return The AppConfig singleton.
#' @examples
#' cfg <- get_app_config()
#' identical(cfg, get_app_config()) # TRUE
get_app_config <- function() {
  if (is.null(.app_config_state$instance)) {
    .app_config_state$instance <- AppConfig$new(.app_config_token, default_app_config())
  }
  .app_config_state$instance
}

#' TEST-ONLY: forget the singleton so the next get_app_config() starts fresh.
#'
#' Singletons are global mutable state; without a reset, one test's settings
#' leak into the next and test order starts to matter. Production code must
#' never call this: other holders keep the old object, which silently splits
#' "the" configuration in two.
#'
#' @return NULL, invisibly.
reset_app_config_for_tests <- function() {
  .app_config_state$instance <- NULL
  invisible(NULL)
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Singleton lesson: runs only when this file is executed.
#'
#' Shows that get_app_config() always hands back the same AppConfig, that a
#' change made through one reference is seen through another, and that the
#' constructor and set() refuse bad calls.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript creational/singleton/singleton.R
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

  cat("== Singleton ==\n")
  a <- get_app_config()
  b <- get_app_config()
  show("get_app_config() twice, identical(a, b)", identical(a, b))
  show("a$keys()", a$keys())
  show("a$get('log_level')", a$get("log_level"))
  # a and b are the same R6 object (a reference), so b sees a's change.
  a$set("log_level", "DEBUG")
  show("a$set('log_level', 'DEBUG'); b$get('log_level')", b$get("log_level"))
  show("b$get('missing', default = 'n/a')", b$get("missing", default = "n/a"))
  # Edge case: unset() removes a key; has() then reports FALSE.
  a$unset("max_connections")
  show("a$unset('max_connections'); a$has('max_connections')", a$has("max_connections"))
  # Error paths: the guarded constructor and an invalid key.
  show("AppConfig$new()", attempt(AppConfig$new()))
  show("a$set('', 1)", attempt(a$set("", 1)))
})
