# Proxy pattern: an object with the same interface as a real service that
# controls access to it. Two classic proxies are shown:
#   * CachingProxy       - answers repeated reads from memory (with an optional
#                          TTL measured by an injected clock).
#   * AccessControlProxy - checks the caller's role before delegating.
# Both are drop-in replacements because they implement DataService$fetch().
#
# Author: Animesh Kumar Dubey

#' Subject interface: something that can fetch a value by key.
DataService <- R6::R6Class(
  "DataService",
  public = list(
    #' @description Fetch a value.
    #' @param key Key string.
    #' @return The value.
    fetch = function(key) stop("fetch() is abstract")
  )
)

#' Real subject: a slow backend. It counts calls so tests can prove that a
#' proxy really avoided work. The delay is injected (default: no real sleep)
#' to keep tests fast and deterministic.
SlowDataService <- R6::R6Class(
  "SlowDataService",
  inherit = DataService,
  public = list(
    #' @field calls Number of fetch() calls that reached this backend.
    calls = 0L,
    #' @description Create the backend.
    #' @param data Named list of key -> value.
    #' @param delay_ms Simulated latency per call.
    #' @param sleep Function(ms) used to wait; defaults to a no-op.
    initialize = function(data = list(), delay_ms = 0, sleep = function(ms) invisible(NULL)) {
      private$data <- as.list(data)
      private$delay_ms <- delay_ms
      private$sleep <- sleep
    },
    #' @description Fetch a value (slow). Unknown keys error with class
    #'   `key_not_found_error`.
    #' @param key Key string.
    #' @return The stored value.
    fetch = function(key) {
      self$calls <- self$calls + 1L
      private$sleep(private$delay_ms)
      value <- private$data[[key]]
      if (is.null(value)) stop(errorCondition(sprintf("key '%s' not found", key), class = "key_not_found_error"))
      value
    },
    #' @description Change a value in the backend (makes caches stale).
    #' @param key Key.
    #' @param value New value.
    #' @return The service, invisibly.
    put = function(key, value) {
      private$data[[key]] <- value
      invisible(self)
    }
  ),
  private = list(data = NULL, delay_ms = 0, sleep = NULL)
)

#' Caching proxy in front of any DataService.
#'
#' Errors are NOT cached: a failed lookup goes to the backend again next time,
#' because caching failures turns a transient fault into a permanent one.
CachingProxy <- R6::R6Class(
  "CachingProxy",
  inherit = DataService,
  public = list(
    #' @field hits Reads answered from the cache.
    hits = 0L,
    #' @field misses Reads forwarded to the backend.
    misses = 0L,
    #' @description Wrap a service.
    #' @param service The real DataService.
    #' @param ttl_ms Entry lifetime in ms; `Inf` (default) never expires.
    #' @param clock Function() returning the current time in ms.
    initialize = function(service, ttl_ms = Inf, clock = function() 0) {
      private$service <- service
      private$ttl_ms <- ttl_ms
      private$clock <- clock
      private$cache <- new.env(parent = emptyenv()) # fresh per instance
    },
    #' @description Fetch through the cache.
    #' @param key Key.
    #' @return The value.
    fetch = function(key) {
      entry <- private$cache[[key]]
      now <- private$clock()
      if (!is.null(entry) && now - entry$stored_at < private$ttl_ms) {
        self$hits <- self$hits + 1L
        return(entry$value)
      }
      self$misses <- self$misses + 1L
      value <- private$service$fetch(key) # may stop(); nothing is cached then
      assign(key, list(value = value, stored_at = now), envir = private$cache)
      value
    },
    #' @description Drop one key (or everything when key is NULL).
    #' @param key Key or NULL.
    #' @return The proxy, invisibly.
    invalidate = function(key = NULL) {
      if (is.null(key)) {
        rm(list = ls(private$cache, all.names = TRUE), envir = private$cache)
      } else if (exists(key, envir = private$cache, inherits = FALSE)) {
        rm(list = key, envir = private$cache)
      }
      invisible(self)
    }
  ),
  private = list(service = NULL, ttl_ms = Inf, clock = NULL, cache = NULL)
)

#' Protection proxy: only callers with an allowed role may fetch.
AccessControlProxy <- R6::R6Class(
  "AccessControlProxy",
  inherit = DataService,
  public = list(
    #' @description Wrap a service with a role check.
    #' @param service The real DataService.
    #' @param role Role of the current caller.
    #' @param allowed_roles Roles permitted to read.
    initialize = function(service, role, allowed_roles = c("admin")) {
      private$service <- service
      private$role <- role
      private$allowed <- allowed_roles
    },
    #' @description Fetch if permitted; otherwise error with class
    #'   `access_denied_error` WITHOUT touching the backend.
    #' @param key Key.
    #' @return The value.
    fetch = function(key) {
      if (!private$role %in% private$allowed) {
        stop(errorCondition(sprintf("role '%s' may not read '%s'", private$role, key),
                            class = "access_denied_error"))
      }
      private$service$fetch(key)
    }
  ),
  private = list(service = NULL, role = NULL, allowed = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Proxy lesson: runs only when this file is executed.
#'
#' Puts a CachingProxy (with a TTL on a fake clock) and an AccessControlProxy in
#' front of the same SlowDataService and counts the real calls that get through.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript structural/proxy/proxy.R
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

  cat("== Proxy ==\n")
  now <- 0
  service <- SlowDataService$new(list(price = 42, stock = 7))
  cache <- CachingProxy$new(service, ttl_ms = 1000, clock = function() now)
  show("cache$fetch('price') twice", c(cache$fetch("price"), cache$fetch("price")))
  show("hits / misses / real calls", c(cache$hits, cache$misses, service$calls))
  # The fake clock moves past the TTL, so the next read goes to the service.
  service$put("price", 45)
  now <- 1500
  show("clock 1500 ms (TTL 1000); fetch('price')", cache$fetch("price"))
  show("hits / misses / real calls", c(cache$hits, cache$misses, service$calls))
  cache$invalidate()
  show("invalidate(); fetch('stock')", cache$fetch("stock"))
  # A failed fetch is not cached: both attempts reach the service.
  show("fetch('nope')", attempt(cache$fetch("nope")))
  show("fetch('nope') again; real calls (failures are never cached)", { attempt(cache$fetch("nope")); service$calls })
  admin <- AccessControlProxy$new(service, role = "admin")
  guest <- AccessControlProxy$new(service, role = "guest")
  show("admin proxy fetch('stock')", admin$fetch("stock"))
  show("guest proxy fetch('stock')", attempt(guest$fetch("stock")))
})
