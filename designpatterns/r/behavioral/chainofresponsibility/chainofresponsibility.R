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
