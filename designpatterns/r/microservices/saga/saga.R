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
