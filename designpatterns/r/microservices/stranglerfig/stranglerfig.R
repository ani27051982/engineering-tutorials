# Strangler Fig pattern: replace a legacy system one route at a time.
#
# Like the fig that grows around a tree until the tree is gone, a new service
# takes over a legacy system piece by piece. A StranglerRouter in front of
# both decides, per path prefix, who answers:
#   * no entry     -> the legacy system (everything not yet migrated);
#   * "migrated"   -> the modern service;
#   * "shadow"     -> legacy answers, but GETs are also sent to the modern
#                     service and differences are logged, so the new code is
#                     tested on real traffic before any user depends on it.
# Prefixes match on path-segment boundaries and the longest prefix wins,
# exactly like the API gateway's router (prefix_matches() from
# microservices/apigateway/apigateway.R, loaded before this file).
# rollback() removes an entry: traffic is back on legacy at once, which is
# what makes migrating route by route safe.
#
# Author: Animesh Kumar Dubey

#' Who answers a path.
LEGACY <- "legacy"
#' @rdname LEGACY
MODERN <- "modern"

#' How a routed prefix is served (values match the fixtures).
RouteMode <- list(SHADOW = "shadow", MIGRATED = "migrated")

#' Signal a strangler_error (an invalid prefix or a step that does not fit
#' the current state).
#' @param ... Message parts, pasted together.
strangler_error <- function(...) {
  stop(errorCondition(paste0(...), class = "strangler_error"))
}

#' Routes each request to the legacy system or the modern service.
#'
#' @examples
#' r <- StranglerRouter$new(function(q) http_response(200L, "old"),
#'                          function(q) http_response(200L, "new"))
#' r$migrate("/orders")
#' r$route("/orders/7") # "modern"
StranglerRouter <- R6::R6Class(
  "StranglerRouter",
  public = list(
    #' @description Front `legacy` and `modern`; at first everything goes to legacy.
    #' @param legacy function(request) -> http_response(): the monolith.
    #' @param modern function(request) -> http_response(): the new service.
    initialize = function(legacy, modern) {
      if (!is.function(legacy) || !is.function(modern)) stop("legacy and modern must be functions")
      private$legacy <- legacy
      private$modern <- modern
      private$modes <- character()
      private$diffs <- character()
    },

    #' @description Start shadowing `prefix`. Errors (class `strangler_error`)
    #'   if the prefix is invalid or already routed in any mode.
    #' @param prefix Starts with "/" and does not end with "/" (except "/").
    #' @return The router, invisibly.
    shadow = function(prefix) {
      private$check(prefix)
      if (prefix %in% names(private$modes)) {
        strangler_error(prefix, " is already ", private$modes[[prefix]])
      }
      private$modes[[prefix]] <- RouteMode$SHADOW
      invisible(self)
    },

    #' @description Send `prefix` to the modern service (from nothing or from
    #'   shadow). Errors if invalid or already migrated.
    #' @param prefix Route prefix.
    #' @return The router, invisibly.
    migrate = function(prefix) {
      private$check(prefix)
      if (identical(unname(private$modes[prefix]), RouteMode$MIGRATED)) {
        strangler_error(prefix, " is already migrated")
      }
      private$modes[[prefix]] <- RouteMode$MIGRATED
      invisible(self)
    },

    #' @description Forget `prefix` so legacy serves it again. Errors if it is
    #'   not routed.
    #' @param prefix Route prefix.
    #' @return The router, invisibly.
    rollback = function(prefix) {
      if (!prefix %in% names(private$modes)) strangler_error(prefix, " is not migrated or shadowed")
      private$modes <- private$modes[names(private$modes) != prefix]
      invisible(self)
    },

    #' @description Who answers `path` (shadowed paths are answered by legacy).
    #' @param path Request path.
    #' @return LEGACY or MODERN.
    route = function(path) {
      if (identical(private$mode_for(path), RouteMode$MIGRATED)) MODERN else LEGACY
    },

    #' @description Serve `request`; in shadow mode also compare the modern
    #'   answer to a GET. The answer is always legacy's unless migrated.
    #' @param request List with `path` and optional `method` (default "GET").
    #' @return http_response() list.
    handle = function(request) {
      mode <- private$mode_for(request$path)
      if (identical(mode, RouteMode$MIGRATED)) return(private$modern(request))
      response <- private$legacy(request)
      method <- if (is.null(request$method)) "GET" else request$method
      # Shadowing a write would perform it twice (two orders, two charges).
      if (identical(mode, RouteMode$SHADOW) && identical(method, "GET")) {
        private$compare(method, request, response)
      }
      response
    },

    #' @description Shadow differences, oldest first.
    #' @return Character vector.
    mismatches = function() private$diffs,

    #' @description "<prefix>=<mode>" for every routed prefix, sorted by prefix.
    #' @return Character vector.
    routes = function() {
      if (length(private$modes) == 0) return(character())
      prefixes <- sort(names(private$modes), method = "radix") # byte order, not locale
      paste0(prefixes, "=", private$modes[prefixes])
    }
  ),
  private = list(
    legacy = NULL, modern = NULL, modes = NULL, diffs = NULL,

    check = function(prefix) {
      valid <- is.character(prefix) && length(prefix) == 1 && startsWith(prefix, "/") &&
        (prefix == "/" || !endsWith(prefix, "/"))
      if (!valid) strangler_error("prefix must start with '/' and not end with '/': ", prefix)
    },

    # Longest matching prefix decides; NULL means no entry (legacy).
    mode_for = function(path) {
      prefixes <- names(private$modes)
      hits <- prefixes[vapply(prefixes, prefix_matches, logical(1), path = path)]
      if (length(hits) == 0) return(NULL)
      private$modes[[hits[[which.max(nchar(hits))]]]]
    },

    # A broken shadow must never affect the user, so its errors are caught.
    compare = function(method, request, legacy) {
      modern <- tryCatch(private$modern(request), error = function(e) NULL)
      same <- !is.null(modern) && modern$status == legacy$status && identical(modern$body, legacy$body)
      if (!same) {
        modern_text <- if (is.null(modern)) "error" else paste0(modern$status, ":", modern$body)
        private$diffs <- c(private$diffs, sprintf("%s %s legacy=%d:%s modern=%s", method, request$path,
                                                  legacy$status, legacy$body, modern_text))
      }
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Strangler Fig lesson: runs only when this file is executed.
#'
#' Moves routes from a legacy app to a modern one prefix by prefix: shadow mode
#' compares answers without serving them, migrate switches traffic, rollback
#' undoes it.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/stranglerfig/stranglerfig.R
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

  cat("== Strangler Fig ==\n")
  # Both apps answer "<path> total=10.00"; the modern one has a formatting bug on /orders/7.
  legacy <- function(req) http_response(200L, sprintf("%s total=10.00", req$path))
  modern <- function(req) http_response(200L, sprintf("%s total=%s", req$path, if (req$path == "/orders/7") "10.0" else "10.00"))
  router <- StranglerRouter$new(legacy, modern)
  get <- function(path) sprintf("%s (route: %s)", router$handle(list(method = "GET", path = path))$body, router$route(path))
  show("no routes yet: route('/orders/7')", router$route("/orders/7"))
  # Shadow: users still get legacy, but the modern answer is compared in the background.
  router$shadow("/orders")
  show("shadow('/orders'); GET /orders/7", get("/orders/7"))
  show("GET /orders/8", get("/orders/8"))
  show("mismatches()", router$mismatches())
  router$migrate("/orders")$migrate("/users")
  show("migrate('/orders'), migrate('/users'); routes()", router$routes())
  show("GET /orders/7", get("/orders/7"))
  show("GET /invoices/1 (never touched)", get("/invoices/1"))
  # Rollback is one call: the prefix falls back to legacy.
  router$rollback("/users")
  show("rollback('/users'); route('/users/3')", router$route("/users/3"))
  show("migrate('/orders') again", attempt(router$migrate("/orders")))
  show("shadow('/billing/')", attempt(router$shadow("/billing/")))
  show("rollback('/invoices')", attempt(router$rollback("/invoices")))
})
