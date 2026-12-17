# Service Discovery pattern: find the address of a healthy instance of a
# service at call time instead of hard-coding it.
#
#   * Every instance registers with a ServiceRegistry (service name, instance
#     id, address) and then sends heartbeats.
#   * An instance whose last heartbeat is ttl_ms old *or older* is expired: it
#     is no longer returned, and evict_expired() removes it. A crashed
#     instance never deregisters, so the TTL is what removes it.
#   * A client-side DiscoveryClient spreads calls over the healthy instances
#     with round robin (client-side discovery; in server-side discovery a
#     load balancer does the lookup).
#
# Behaviour matches fixtures/regression/servicediscovery.json. Time comes from
# an injected clock function so tests never sleep.
#
# Author: Animesh Kumar Dubey

# One registry key per (service, instance id). The unit separator cannot occur
# in a sensible name, so two different pairs never share a key.
discovery_key <- function(service, instance_id) paste0(service, "\u001f", instance_id)

discovery_blank <- function(x) !is.character(x) || length(x) != 1 || is.na(x) || trimws(x) == ""

#' Registry of service instances with heartbeats and a TTL.
#'
#' Errors are conditions with classes `invalid_argument_error` (blank names,
#' ttl < 1), `unknown_instance_error` (heartbeat for an unknown or expired
#' instance), `unknown_service_error` and `no_healthy_instance_error`.
#'
#' @examples
#' now <- 0
#' registry <- ServiceRegistry$new(ttl_ms = 1000, clock = function() now)
#' registry$register("orders", "o-1", "10.0.0.1:8080")
#' now <- 1000 # no heartbeat for a whole TTL: o-1 has expired
ServiceRegistry <- R6::R6Class(
  "ServiceRegistry",
  public = list(
    #' @description Create an empty registry.
    #' @param ttl_ms How long an instance stays healthy after its last
    #'   heartbeat (>= 1).
    #' @param clock function() returning the current time in ms.
    initialize = function(ttl_ms, clock = function() 0) {
      if (!is.numeric(ttl_ms) || ttl_ms < 1) {
        stop(errorCondition("ttl_ms must be >= 1", class = "invalid_argument_error"))
      }
      private$ttl <- ttl_ms
      private$clock <- clock
    },

    #' @description Register an instance. Registering the same (service,
    #'   instance_id) again replaces the address and counts as a heartbeat;
    #'   that is how an expired instance comes back.
    #' @param service Service name.
    #' @param instance_id Instance id, unique per service.
    #' @param address Network address.
    #' @return NULL, invisibly.
    register = function(service, instance_id, address) {
      if (discovery_blank(service) || discovery_blank(instance_id) || discovery_blank(address)) {
        stop(errorCondition("service, instance_id and address must not be blank",
                            class = "invalid_argument_error"))
      }
      private$instances[[discovery_key(service, instance_id)]] <- list(
        service = service, instance_id = instance_id, address = address,
        last_heartbeat_ms = private$clock()
      )
      invisible(NULL)
    },

    #' @description Refresh an instance's lease. An instance that has already
    #'   expired is removed and the heartbeat fails: quietly reviving it would
    #'   hide that callers were already told it was gone.
    #' @param service Service name.
    #' @param instance_id Instance id.
    #' @return NULL, invisibly; errors with `unknown_instance_error`.
    heartbeat = function(service, instance_id) {
      key <- discovery_key(service, instance_id)
      instance <- private$instances[[key]]
      now <- private$clock()
      if (is.null(instance)) {
        stop(errorCondition(sprintf("%s/%s is not registered", service, instance_id),
                            class = "unknown_instance_error"))
      }
      if (private$expired(instance, now)) {
        private$instances[[key]] <- NULL
        stop(errorCondition(sprintf("%s/%s expired; register again", service, instance_id),
                            class = "unknown_instance_error"))
      }
      private$instances[[key]]$last_heartbeat_ms <- now
      invisible(NULL)
    },

    #' @description Remove an instance (graceful shutdown). Idempotent.
    #' @param service Service name.
    #' @param instance_id Instance id.
    #' @return TRUE if it was registered, else FALSE.
    deregister = function(service, instance_id) {
      key <- discovery_key(service, instance_id)
      found <- !is.null(private$instances[[key]])
      private$instances[[key]] <- NULL
      found
    },

    #' @description Remove every expired instance.
    #' @return Number of instances removed (integer).
    evict_expired = function() {
      now <- private$clock()
      dead <- vapply(private$instances, function(i) private$expired(i, now), logical(1))
      private$instances <- private$instances[!dead]
      sum(dead)
    },

    #' @description Healthy instances of a service, sorted by instance id.
    #'   Expired instances are never returned, even before evict_expired().
    #' @param service Service name.
    #' @return List of instances (lists with service, instance_id, address,
    #'   last_heartbeat_ms). Errors with `unknown_service_error` when nothing
    #'   is registered for the service and `no_healthy_instance_error` when
    #'   every instance has expired: a typo is not an outage.
    healthy_instances = function(service) {
      now <- private$clock()
      known <- Filter(function(i) i$service == service, private$instances)
      if (length(known) == 0) {
        stop(errorCondition(sprintf("no instance of %s is registered", service),
                            class = "unknown_service_error"))
      }
      healthy <- Filter(function(i) !private$expired(i, now), known)
      if (length(healthy) == 0) {
        stop(errorCondition(sprintf("every instance of %s has expired", service),
                            class = "no_healthy_instance_error"))
      }
      ids <- vapply(healthy, function(i) i$instance_id, character(1))
      # radix = byte order, independent of the locale, like every other language.
      unname(healthy[order(ids, method = "radix")])
    }
  ),
  private = list(
    ttl = 1,
    clock = NULL,
    instances = list(),
    # ">=": at exactly ttl_ms the instance is already gone.
    expired = function(instance, now) now - instance$last_heartbeat_ms >= private$ttl
  )
)

#' Client-side load balancing: round robin over a registry's healthy
#' instances, with one counter per service.
#'
#' @examples
#' registry <- ServiceRegistry$new(1000)
#' registry$register("orders", "o-1", "a:80")
#' registry$register("orders", "o-2", "b:80")
#' client <- DiscoveryClient$new(registry)
#' client$next_instance("orders")$address # "a:80", then "b:80", "a:80", ...
DiscoveryClient <- R6::R6Class(
  "DiscoveryClient",
  public = list(
    #' @description Create a client over a registry (R6 objects are shared by
    #'   reference, so later registrations are seen).
    #' @param registry A ServiceRegistry.
    initialize = function(registry) {
      private$registry <- registry
    },

    #' @description The next healthy instance, round robin. The counter is
    #'   taken modulo the *current* healthy list, so it stays in range while
    #'   instances come and go; a failed lookup does not move it.
    #' @param service Service name.
    #' @return One instance (list); errors as healthy_instances() does.
    next_instance = function(service) {
      healthy <- private$registry$healthy_instances(service)
      counter <- private$counters[[service]]
      if (is.null(counter)) counter <- 0
      private$counters[[service]] <- counter + 1
      healthy[[counter %% length(healthy) + 1]]
    }
  ),
  private = list(registry = NULL, counters = list())
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Service Discovery lesson: runs only when this file is executed.
#'
#' Registers instances with heartbeats and a TTL on a fake clock, balances
#' calls round-robin over the healthy ones, and shows expiry and lookup errors.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/servicediscovery/servicediscovery.R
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

  cat("== Service Discovery ==\n")
  now <- 0
  registry <- ServiceRegistry$new(ttl_ms = 10000, clock = function() now)
  registry$register("orders", "o-a", "10.0.0.1:8080")
  registry$register("orders", "o-b", "10.0.0.2:8080")
  client <- DiscoveryClient$new(registry)
  pick <- function() client$next_instance("orders")$address
  show("next_instance('orders') x3 (round-robin)", c(pick(), pick(), pick()))
  # o-a keeps sending heartbeats; o-b goes silent.
  now <- 6000; registry$heartbeat("orders", "o-a")
  now <- 12000
  show("t=12 s, o-b silent for 12 s: healthy instances",
       vapply(registry$healthy_instances("orders"), function(i) i$instance_id, ""))
  show("next_instance('orders') x2", c(pick(), pick()))
  show("evict_expired() removed", registry$evict_expired())
  show("heartbeat('orders', 'o-b') after eviction", attempt(registry$heartbeat("orders", "o-b")))
  show("deregister('orders', 'o-a')", registry$deregister("orders", "o-a"))
  show("next_instance('orders') with none left", attempt(pick()))
  show("register('', 'x', 'y')", attempt(registry$register("", "x", "y")))
})
