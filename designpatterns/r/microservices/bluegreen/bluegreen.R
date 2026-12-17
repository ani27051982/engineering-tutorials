# Blue/Green Deployment pattern: two environments, one live, an atomic switch.
#
# "blue" and "green" are identical environments. One is live and takes all
# traffic; the other is idle. A release goes like this:
#   1. deploy() the new version to the idle environment (users see nothing);
#   2. begin_switch() health-checks it and refuses an unhealthy one;
#   3. complete_switch() flips the router in one assignment, so no request
#      ever sees a half-switched state;
#   4. if anything looks wrong, rollback() flips straight back: the old
#      version is still running on the other side, so rollback is instant and
#      needs no health check.
# The switch has two phases so the in-between state is visible and guarded:
# while a switch is in progress, deploying or starting a second switch is an
# error. Rules: designpatterns/contracts/microservices_deployment.md.
#
# Author: Animesh Kumar Dubey

#' Environment names.
BLUE <- "blue"
#' @rdname BLUE
GREEN <- "green"

#' Signal a deployment_error (a deploy, switch or rollback not allowed now).
#' @param ... Message parts, pasted together.
deployment_error <- function(...) {
  stop(errorCondition(paste0(...), class = "deployment_error"))
}

#' Two environments behind one router.
#'
#' @examples
#' svc <- function(v) function(q) http_response(200L, if (q$path == "/health") "ok" else v)
#' d <- BlueGreenDeployment$new("v1", svc("v1"))
#' d$deploy("v2", svc("v2")) # "green"
#' d$switch_over()           # "green"
#' d$rollback()              # "blue", instantly
BlueGreenDeployment <- R6::R6Class(
  "BlueGreenDeployment",
  public = list(
    #' @description Start with `initial_version` live on blue and green empty.
    #' @param initial_version Version label.
    #' @param initial_handler function(request) -> http_response().
    #' @param health_path Path whose GET must answer 200 for a healthy side.
    initialize = function(initial_version, initial_handler, health_path = "/health") {
      if (!is.function(initial_handler)) stop("initial_handler must be a function")
      private$envs <- list(blue = list(version = initial_version, handler = initial_handler),
                           green = NULL)
      private$live_env <- BLUE
      private$health_path <- health_path
    },

    #' @description Name of the environment taking traffic.
    #' @return BLUE or GREEN.
    live = function() private$live_env,

    #' @description Name of the other environment.
    #' @return BLUE or GREEN.
    idle = function() if (private$live_env == BLUE) GREEN else BLUE,

    #' @description The version deployed to `env`, or "" when it is empty.
    #'   Errors for a name other than BLUE or GREEN.
    #' @param env Environment name.
    #' @return Character.
    version_of = function(env) {
      if (!(is.character(env) && length(env) == 1 && env %in% c(BLUE, GREEN))) {
        deployment_error("unknown environment ", env)
      }
      d <- private$envs[[env]]
      if (is.null(d)) "" else d$version
    },

    #' @description TRUE between begin_switch() and complete_switch()/abort_switch().
    #' @return Logical.
    is_switching = function() private$switching,

    #' @description Install `version` on the idle environment.
    #' @param version Version label.
    #' @param handler function(request) -> http_response().
    #' @return The idle environment's name.
    deploy = function(version, handler) {
      if (private$switching) deployment_error("a switch is in progress")
      if (!is.function(handler)) stop("handler must be a function")
      target <- self$idle()
      private$envs[[target]] <- list(version = version, handler = handler)
      # The idle side *was* the rollback target; it now runs something else.
      private$rollback_target <- NULL
      target
    },

    #' @description Health-check the idle environment and reserve the switch.
    #'   Errors if a switch is in progress or the idle side is empty or
    #'   unhealthy; on error nothing changes.
    #' @return The target environment's name.
    begin_switch = function() {
      if (private$switching) deployment_error("a switch is already in progress")
      target <- self$idle()
      d <- private$envs[[target]]
      if (is.null(d)) deployment_error(target, " has nothing deployed")
      # Reserve only after the check passed, so a failed check leaves no
      # half-started switch behind.
      if (!private$healthy(d)) deployment_error(target, " (", d$version, ") failed its health check")
      private$switching <- TRUE
      target
    },

    #' @description Flip traffic to the reserved target. Errors when no switch
    #'   is in progress.
    #' @return The new live name.
    complete_switch = function() {
      if (!private$switching) deployment_error("no switch in progress")
      target <- self$idle()
      private$rollback_target <- private$live_env
      private$live_env <- target # the single assignment every request sees
      private$switching <- FALSE
      target
    },

    #' @description Cancel a reserved switch; the live side never changed.
    #' @return NULL, invisibly.
    abort_switch = function() {
      if (!private$switching) deployment_error("no switch in progress")
      private$switching <- FALSE
      invisible(NULL)
    },

    #' @description begin_switch() then complete_switch().
    #' @return The new live name.
    switch_over = function() {
      self$begin_switch()
      self$complete_switch()
    },

    #' @description Send traffic back to the previous environment at once,
    #'   with no health check (it was serving a moment ago). Errors while
    #'   switching or with no rollback target.
    #' @return The new live name.
    rollback = function() {
      if (private$switching) deployment_error("a switch is in progress")
      if (is.null(private$rollback_target)) deployment_error("nothing to roll back to")
      target <- private$rollback_target
      private$rollback_target <- private$live_env
      private$live_env <- target
      target
    },

    #' @description Serve `request` from the live environment.
    #' @param request Request list.
    #' @return http_response() list.
    handle = function(request) private$envs[[private$live_env]]$handler(request)
  ),
  private = list(
    envs = NULL, live_env = NULL, rollback_target = NULL, switching = FALSE, health_path = NULL,

    # Healthy = 200 on the health path; an error is unhealthy, not a crash.
    healthy = function(d) {
      res <- tryCatch(d$handler(list(method = "GET", path = private$health_path, headers = list())),
                      error = function(e) NULL)
      !is.null(res) && identical(as.integer(res$status), 200L)
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Blue/Green lesson: runs only when this file is executed.
#'
#' Deploys a new version to the idle colour, health-checks it, switches all
#' traffic in one assignment, rolls back instantly, and refuses an unhealthy deploy.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/bluegreen/bluegreen.R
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

  cat("== Blue/Green ==\n")
  app <- function(version, healthy = TRUE) function(req) {
    if (req$path == "/health") return(http_response(if (healthy) 200L else 500L, "health"))
    http_response(200L, sprintf("hello from %s", version))
  }
  d <- BlueGreenDeployment$new("v1", app("v1"))
  serve <- function() d$handle(list(method = "GET", path = "/"))$body
  show("live / idle / serving", c(d$live(), d$idle(), serve()))
  # The new version goes to the idle side; users still see v1.
  show("deploy('v2') to", d$deploy("v2", app("v2")))
  show("serving while v2 waits on green", serve())
  show("switch_over(), returns the new live side", d$switch_over())
  show("serving", serve())
  show("rollback(), returns the new live side", d$rollback())
  show("serving after rollback", serve())
  show("rollback() again (forward to green)", d$rollback())
  # A deploy that fails its health check never receives traffic.
  d$deploy("v3", app("v3", healthy = FALSE))
  show("deploy('v3', unhealthy) to blue; switch_over()", attempt(d$switch_over()))
  show("still live / serving", c(d$live(), serve()))
  # Two-step switch: no deploy may land while a switch is in progress.
  d$deploy("v4", app("v4"))
  d$begin_switch()
  show("begin_switch(); deploy('v5')", attempt(d$deploy("v5", app("v5"))))
  show("complete_switch(); live / serving", c(d$complete_switch(), serve()))
  show("version_of('red')", attempt(d$version_of("red")))
})
