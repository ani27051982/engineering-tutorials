# Saga pattern (orchestrated): a business transaction that spans several
# services is split into local steps, each with a compensating action. There
# is no distributed rollback, so when step k fails the orchestrator runs the
# compensations of steps k-1 .. 1 in REVERSE order.
#
# Log format (fixtures/regression/saga.json): "do:<step>", "fail:<step>",
# "undo:<step>". The failing step itself is not compensated: it never
# completed, so there is nothing to undo.
#
# Compensation failures are recorded as "undo_failed:<step>" and the
# orchestrator keeps compensating the remaining steps; the saga then ends in
# status COMPENSATION_FAILED, which in a real system pages a human.
#
# Author: Animesh Kumar Dubey

#' Define one saga step.
#'
#' @param name Step name used in the log.
#' @param action function(context) doing the work; an error means failure.
#' @param compensate function(context) undoing a *completed* action.
#' @return An object of class `saga_step`.
saga_step <- function(name, action, compensate = function(context) NULL) {
  stopifnot(is.character(name), length(name) == 1, is.function(action), is.function(compensate))
  structure(list(name = name, action = action, compensate = compensate), class = "saga_step")
}

#' Saga orchestrator.
#'
#' Steps share a `context` environment so a later step (or a compensation)
#' can read what an earlier step produced, e.g. a payment id to refund.
SagaOrchestrator <- R6::R6Class(
  "SagaOrchestrator",
  public = list(
    #' @description Create an orchestrator.
    #' @param steps Optional list of saga_step objects.
    initialize = function(steps = list()) {
      for (s in steps) self$add_step(s)
    },

    #' @description Append a step.
    #' @param step A saga_step.
    #' @return The orchestrator, invisibly.
    add_step = function(step) {
      if (!inherits(step, "saga_step")) stop("step must be created with saga_step()")
      private$steps[[length(private$steps) + 1]] <- step
      invisible(self)
    },

    #' @description Run all steps; compensate on the first failure.
    #' @param context Environment shared by all steps (created if NULL).
    #' @return List: `status` ("COMPLETED", "COMPENSATED" or
    #'   "COMPENSATION_FAILED"), `log` (character), `error` (the failing
    #'   condition or NULL), `context`.
    execute = function(context = NULL) {
      if (is.null(context)) context <- new.env(parent = emptyenv())
      log <- character()
      done <- list()
      for (step in private$steps) {
        err <- tryCatch({
          step$action(context)
          NULL
        }, error = function(e) e)
        if (is.null(err)) {
          log <- c(log, paste0("do:", step$name))
          done[[length(done) + 1]] <- step
          next
        }
        log <- c(log, paste0("fail:", step$name))
        status <- "COMPENSATED"
        for (prev in rev(done)) {
          undo_err <- tryCatch({
            prev$compensate(context)
            NULL
          }, error = function(e) e)
          if (is.null(undo_err)) {
            log <- c(log, paste0("undo:", prev$name))
          } else {
            log <- c(log, paste0("undo_failed:", prev$name))
            status <- "COMPENSATION_FAILED"
          }
        }
        return(list(status = status, log = log, error = err, context = context))
      }
      list(status = "COMPLETED", log = log, error = NULL, context = context)
    }
  ),
  private = list(steps = list())
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Saga lesson: runs only when this file is executed.
#'
#' Runs an order saga that completes, one that fails at shipping and compensates
#' the earlier steps in reverse order, and one whose compensation also fails.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/saga/saga.R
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

  cat("== Saga ==\n")
  steps <- function(fail_at = "", undo_fails = "") {
    make <- function(name) saga_step(name,
      action = function(ctx) {
        if (name == fail_at) stop(sprintf("%s failed", name))
        assign(name, TRUE, envir = ctx)
      },
      compensate = function(ctx) {
        if (name == undo_fails) stop(sprintf("cannot undo %s", name))
        assign(name, FALSE, envir = ctx)
      })
    lapply(c("reserve_stock", "charge_card", "ship_order"), make)
  }
  ok <- SagaOrchestrator$new(steps())$execute()
  show("all steps succeed: status", ok$status)
  show("log", ok$log)
  failed <- SagaOrchestrator$new(steps(fail_at = "ship_order"))$execute()
  show("ship_order fails: status", failed$status)
  # Completed steps are undone newest first.
  show("log", failed$log)
  show("error", conditionMessage(failed$error))
  show("context after compensation: stock / card", c(failed$context$reserve_stock, failed$context$charge_card))
  worse <- SagaOrchestrator$new(steps(fail_at = "ship_order", undo_fails = "charge_card"))$execute()
  show("refund also fails: status", worse$status)
  show("log", worse$log)
  # Edge case: a saga with no steps completes trivially.
  show("SagaOrchestrator$new()$execute()$status", SagaOrchestrator$new()$execute()$status)
  show("add_step(list(name = 'x'))", attempt(SagaOrchestrator$new()$add_step(list(name = "x"))))
})
