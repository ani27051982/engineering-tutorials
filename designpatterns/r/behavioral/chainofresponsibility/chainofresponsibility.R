# Chain of Responsibility: an expense claim (in cents) walks a chain of
# approvers until one of them approves it.
#
#   TeamLead (<= 100000) --> Manager (<= 500000) --> Director (<= 2000000)
#
# Each handler knows only its successor and decides only for itself; the
# client holds the head of the chain. Rules (fixtures/regression/
# chainofresponsibility.json, contract designpatterns/contracts/gof2.md):
#   * limits are inclusive: exactly 100000 stays with the TeamLead;
#   * every handler that looks at the claim is recorded in `path`, so a
#     rejection still shows who was asked;
#   * nobody approving gives approved_by = REJECTED ("rejected");
#   * a negative amount raises `invalid_amount_error` before any handler
#     looks at it (zero is a valid claim).
#
# Author: Animesh Kumar Dubey

#' Value of `approved_by` when nobody in the chain could approve.
REJECTED <- "rejected"

#' The outcome of one claim.
#' @param approved_by Name of the approving handler, or REJECTED.
#' @param path Character vector: every handler that looked at the claim.
#' @return A list of class "ApprovalResult" with `approved_by`, `path`, `approved`.
ApprovalResult <- function(approved_by, path) {
  structure(
    list(approved_by = approved_by, path = as.character(path), approved = approved_by != REJECTED),
    class = "ApprovalResult"
  )
}

#' Handler base class: approve if within the limit, otherwise pass it on.
#'
#' Subclasses set the name and limit; override `can_approve()` to give one
#' handler a different rule without touching the others.
Approver <- R6::R6Class(
  "Approver",
  public = list(
    #' @field name Handler name used in results.
    name = NULL,
    #' @field limit_cents Highest amount this handler may approve (inclusive).
    limit_cents = NULL,
    #' @description Create a handler with no successor.
    #' @param name Handler name.
    #' @param limit_cents Whole number of cents.
    initialize = function(name, limit_cents) {
      self$name <- name
      self$limit_cents <- limit_cents
    },
    #' @description Link a successor.
    #' @param handler Another Approver.
    #' @return `handler`, so `a$set_next(b)$set_next(c)` builds a -> b -> c.
    set_next = function(handler) {
      private$successor <- handler
      handler
    },
    #' @description The successor.
    #' @return An Approver, or NULL at the end of the chain.
    next_handler = function() private$successor,
    #' @description Does this handler approve the amount itself?
    #' @param amount_cents Amount in cents.
    #' @return Logical.
    can_approve = function(amount_cents) amount_cents <= self$limit_cents,
    #' @description Start the walk at this handler.
    #' @param amount_cents Whole, non-negative number of cents.
    #' @return An ApprovalResult.
    approve = function(amount_cents) {
      # Validate once, at the entry point, not in every handler.
      if (!is.numeric(amount_cents) || length(amount_cents) != 1 || is.na(amount_cents) ||
          amount_cents != floor(amount_cents) || amount_cents < 0) {
        stop(errorCondition(
          sprintf("amount must be a non-negative whole number of cents: %s", format(amount_cents)),
          class = "invalid_amount_error"
        ))
      }
      path <- character()
      handler <- self
      # A loop rather than recursion: each step asks the current handler and
      # moves to its successor, so the walk is easy to follow and to stop.
      while (!is.null(handler)) {
        path <- c(path, handler$name) # record before deciding
        if (handler$can_approve(amount_cents)) return(ApprovalResult(handler$name, path))
        handler <- handler$next_handler()
      }
      ApprovalResult(REJECTED, path)
    }
  ),
  private = list(successor = NULL)
)

#' Approves claims up to 1,000.00 (100000 cents).
TeamLead <- R6::R6Class("TeamLead", inherit = Approver, public = list(
  #' @description A TeamLead with no successor.
  initialize = function() super$initialize("TeamLead", 100000)
))

#' Approves claims up to 5,000.00 (500000 cents).
Manager <- R6::R6Class("Manager", inherit = Approver, public = list(
  #' @description A Manager with no successor.
  initialize = function() super$initialize("Manager", 500000)
))

#' Approves claims up to 20,000.00 (2000000 cents).
Director <- R6::R6Class("Director", inherit = Approver, public = list(
  #' @description A Director with no successor.
  initialize = function() super$initialize("Director", 2000000)
))

#' The standard chain TeamLead -> Manager -> Director.
#' @return The head (a TeamLead).
default_chain <- function() {
  head <- TeamLead$new()
  head$set_next(Manager$new())$set_next(Director$new())
  head
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Chain of Responsibility lesson: runs only when this file is executed.
#'
#' Sends expense claims of different sizes down the default approval chain and
#' prints who approved each one and the path it walked.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/chainofresponsibility/chainofresponsibility.R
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

  cat("== Chain of Responsibility ==\n")
  chain <- default_chain()
  describe <- function(r) sprintf("approved_by=%s path=%s", r$approved_by, paste(r$path, collapse = " > "))
  for (amount in c(25000, 100000, 100001, 1500000, 2500000, 0)) {
    show(sprintf("approve(%.0f cents)", amount), describe(chain$approve(amount)))
  }
  # The client can start further down: a chain is just a linked list of handlers.
  show("Manager$new()$approve(50000) (no successor)", describe(Manager$new()$approve(50000)))
  show("Manager alone, approve(600000)", describe(Manager$new()$approve(600000)))
  show("approve(-5)", attempt(chain$approve(-5)))
  show("approve(12.5)", attempt(chain$approve(12.5)))
})
