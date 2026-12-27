# Health Check pattern: liveness vs readiness.
#
# The platform asks a service two different questions:
#
# * Liveness (/health/live): "is this process itself broken?" A failing
#   liveness probe makes the orchestrator RESTART the instance. It must never
#   look at dependencies: if the database is down, restarting every instance
#   fixes nothing and turns an outage into a restart storm.
# * Readiness (/health/ready): "can this instance serve requests right now?"
#   It runs one check per component and aggregates:
#
#     any critical component DOWN  -> "DOWN"      (HTTP 503: leave the load balancer)
#     else any component DOWN      -> "DEGRADED"  (HTTP 200: serve without the optional feature)
#     else                         -> "UP"        (HTTP 200)
#
# A check that errors counts as DOWN with the error message as its details:
# one broken check never breaks the endpoint. Checks can be expensive and
# probes come every few seconds, so each component's result is cached for
# `ttl_ms` on the injected clock. Behaviour matches
# fixtures/regression/healthcheck.json.
#
# Author: Animesh Kumar Dubey

#' One check's answer.
#' @param status "UP" or "DOWN".
#' @param details Free text for humans and dashboards.
#' @return list(status, details).
check_result <- function(status, details = "") {
  stopifnot(status %in% c("UP", "DOWN", "DEGRADED"))
  list(status = status, details = details)
}

#' A healthy check result.
#' @param details Optional text.
check_up <- function(details = "") check_result("UP", details)

#' An unhealthy check result.
#' @param details Why.
check_down <- function(details) check_result("DOWN", details)

#' Registry of component checks plus the liveness and readiness probes.
#'
#' Reports are list(status, http_status, components), where `components`
#' maps name -> list(name, status, critical, details) (empty for liveness).
#'
#' @examples
#' health <- HealthChecker$new(clock = function() 0, ttl_ms = 0)
#' health$register("database", TRUE, function() check_up())
#' health$register("recommendations", FALSE, function() stop("timeout"))
#' health$readiness()$status   # "DEGRADED"
HealthChecker <- R6::R6Class(
  "HealthChecker",
  public = list(
    #' @description Create a checker.
    #' @param clock function() returning the current time in ms.
    #' @param ttl_ms How long a component's result is reused (0 = never).
    #' @param liveness_probe function() returning a check result; the default
    #'   always says UP (a process that can answer is alive).
    initialize = function(clock, ttl_ms, liveness_probe = NULL) {
      if (ttl_ms < 0) stop("ttl_ms must be >= 0")
      private$clock <- clock
      private$ttl <- ttl_ms
      private$liveness_probe <- if (is.null(liveness_probe)) function() check_up() else liveness_probe
    },

    #' @description Add a component.
    #' @param name Non-empty, unique name.
    #' @param critical TRUE if a DOWN here makes the whole service DOWN.
    #' @param check function() returning a check result (may error).
    #' @return NULL, invisibly.
    register = function(name, critical, check) {
      if (!nzchar(name)) stop("name must not be empty")
      if (!is.null(private$components[[name]])) stop(sprintf("component '%s' already registered", name))
      private$components[[name]] <- list(critical = critical, check = check, last = NULL, checked_at = 0)
      invisible(NULL)
    },

    #' @description Run only the liveness probe: never the component checks,
    #'   never cached.
    #' @return Report with status "UP" (200) or "DOWN" (503).
    liveness = function() {
      if (private$run(private$liveness_probe)$status == "UP") {
        list(status = "UP", http_status = 200L, components = list())
      } else {
        list(status = "DOWN", http_status = 503L, components = list())
      }
    },

    #' @description Run (or reuse) every component check, in name order, and
    #'   aggregate.
    #' @return Report.
    readiness = function() {
      now <- private$clock()
      components <- list()
      for (name in sort(as.character(names(private$components)), method = "radix")) {
        component <- private$components[[name]]
        # At exactly ttl_ms the check runs again (`<`, not `<=`).
        if (is.null(component$last) || now - component$checked_at >= private$ttl) {
          component$last <- private$run(component$check)
          component$checked_at <- now
          private$components[[name]] <- component
        }
        components[[name]] <- list(name = name, status = component$last$status,
                                   critical = component$critical, details = component$last$details)
      }
      down <- Filter(function(c) c$status == "DOWN", components)
      if (any(vapply(down, function(c) isTRUE(c$critical), logical(1)))) {
        return(list(status = "DOWN", http_status = 503L, components = components))
      }
      if (length(down) > 0) {
        # Still 200: the instance can serve its core traffic, so the load
        # balancer should keep it; dashboards see DEGRADED.
        return(list(status = "DEGRADED", http_status = 200L, components = components))
      }
      list(status = "UP", http_status = 200L, components = components)
    }
  ),
  private = list(
    clock = NULL,
    ttl = 0,
    liveness_probe = NULL,
    components = list(),

    # Run one check; an error is a DOWN result, never a broken endpoint.
    run = function(check) {
      result <- tryCatch(check(), error = function(e) check_down(paste("check failed:", conditionMessage(e))))
      # TRUE is the value of many an R check, but `TRUE$status` is an error.
      if (!is.list(result) || is.null(result$status)) return(check_down("check returned nothing"))
      # A single check answers UP or DOWN; DEGRADED only describes the aggregate.
      if (result$status != "UP") result$status <- "DOWN"
      result
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Health Check lesson: runs only when this file is executed.
#'
#' Registers critical and optional components with a HealthChecker, reports
#' liveness vs readiness (UP / DEGRADED / DOWN) and shows the TTL cache.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/healthcheck/healthcheck.R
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

  cat("== Health Check ==\n")
  now <- 0
  db_ok <- TRUE; cache_ok <- TRUE; checks_run <- 0
  checker <- HealthChecker$new(clock = function() now, ttl_ms = 5000)
  checker$register("database", critical = TRUE, function() {
    checks_run <<- checks_run + 1
    if (db_ok) check_up("12 ms") else check_down("connection refused")
  })
  checker$register("cache", critical = FALSE, function() {
    if (cache_ok) check_up() else stop("redis timeout")
  })
  summary <- function(r) {
    parts <- vapply(r$components, function(c) sprintf("%s=%s", c$name, c$status), "")
    trimws(sprintf("%s (HTTP %d) %s", r$status, r$http_status, paste(parts, collapse = " ")))
  }
  show("liveness()", summary(checker$liveness()))
  show("t=0 readiness()", summary(checker$readiness()))
  # A failing optional dependency degrades the service but keeps it in rotation.
  cache_ok <- FALSE
  now <- 6000
  show("t=6 s, cache throws: readiness()", summary(checker$readiness()))
  show("cache details", checker$readiness()$components$cache$details)
  # Within the TTL the cached result is served: the database check is not re-run.
  db_ok <- FALSE
  now <- 7000
  show("t=7 s, database down but cached: readiness()", summary(checker$readiness()))
  show("database checks run so far", checks_run)
  now <- 11000
  show("t=11 s, TTL expired: readiness()", summary(checker$readiness()))
  # Liveness ignores dependencies: restarting would not fix the database.
  show("liveness() while the database is down", summary(checker$liveness()))
  show("register('database') again", attempt(checker$register("database", TRUE, check_up)))
})
