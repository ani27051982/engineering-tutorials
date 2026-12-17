# State pattern: an Order delegates every event to its current state object.
# Each state class knows only its own outgoing transitions and returns the
# next state; anything it does not override falls through to the base class,
# which rejects the event. Adding a state means adding a class, not editing a
# giant switch statement.
#
#   NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
#    |            |
#    +--cancel----+--cancel--> CANCELLED
#
# Invariant: a rejected event raises `invalid_transition_error` and leaves the
# order's state exactly as it was.
#
# Author: Animesh Kumar Dubey

#' Base state: every event is invalid unless a subclass overrides it.
OrderState <- R6::R6Class(
  "OrderState",
  public = list(
    #' @field name State name, e.g. "NEW".
    name = NA_character_,
    #' @description Handle "pay".
    #' @param order The Order (context).
    #' @return Next OrderState.
    pay = function(order) private$reject("pay"),
    #' @description Handle "ship".
    #' @param order The Order.
    #' @return Next OrderState.
    ship = function(order) private$reject("ship"),
    #' @description Handle "deliver".
    #' @param order The Order.
    #' @return Next OrderState.
    deliver = function(order) private$reject("deliver"),
    #' @description Handle "cancel".
    #' @param order The Order.
    #' @return Next OrderState.
    cancel = function(order) private$reject("cancel"),
    #' @description Is this a final state?
    #' @return Logical.
    is_terminal = function() FALSE
  ),
  private = list(
    # Shared "not allowed in this state" error; carries event and state fields.
    reject = function(event) {
      stop(errorCondition(
        sprintf("cannot '%s' an order in state %s", event, self$name),
        class = "invalid_transition_error", event = event, state = self$name
      ))
    }
  )
)

#' NEW: may be paid or cancelled.
NewState <- R6::R6Class("NewState", inherit = OrderState, public = list(
  #' @field name "NEW".
  name = "NEW",
  #' @description Pay -> PAID.
  #' @param order The Order.
  #' @return PaidState.
  pay = function(order) PaidState$new(),
  #' @description Cancel -> CANCELLED.
  #' @param order The Order.
  #' @return CancelledState.
  cancel = function(order) CancelledState$new()
))

#' PAID: may be shipped or cancelled (refund).
PaidState <- R6::R6Class("PaidState", inherit = OrderState, public = list(
  #' @field name "PAID".
  name = "PAID",
  #' @description Ship -> SHIPPED.
  #' @param order The Order.
  #' @return ShippedState.
  ship = function(order) ShippedState$new(),
  #' @description Cancel -> CANCELLED.
  #' @param order The Order.
  #' @return CancelledState.
  cancel = function(order) CancelledState$new()
))

#' SHIPPED: may only be delivered (too late to cancel).
ShippedState <- R6::R6Class("ShippedState", inherit = OrderState, public = list(
  #' @field name "SHIPPED".
  name = "SHIPPED",
  #' @description Deliver -> DELIVERED.
  #' @param order The Order.
  #' @return DeliveredState.
  deliver = function(order) DeliveredState$new()
))

#' DELIVERED: terminal.
DeliveredState <- R6::R6Class("DeliveredState", inherit = OrderState, public = list(
  #' @field name "DELIVERED".
  name = "DELIVERED",
  #' @description Terminal state.
  #' @return TRUE.
  is_terminal = function() TRUE
))

#' CANCELLED: terminal.
CancelledState <- R6::R6Class("CancelledState", inherit = OrderState, public = list(
  #' @field name "CANCELLED".
  name = "CANCELLED",
  #' @description Terminal state.
  #' @return TRUE.
  is_terminal = function() TRUE
))

#' Map a state name back to a fresh state object (used by restore()).
#'
#' @param name State name.
#' @return An OrderState.
order_state_from_name <- function(name) {
  switch(name,
    NEW = NewState$new(), PAID = PaidState$new(), SHIPPED = ShippedState$new(),
    DELIVERED = DeliveredState$new(), CANCELLED = CancelledState$new(),
    stop(sprintf("unknown order state '%s'", name))
  )
}

#' Context: an order whose behaviour depends on its current state object.
Order <- R6::R6Class(
  "Order",
  public = list(
    #' @field id Order id.
    id = NULL,
    #' @description Create an order in state NEW.
    #' @param id Order id.
    initialize = function(id = "order-1") {
      self$id <- id
      private$current <- NewState$new()
      private$log <- "NEW"
    },
    #' @description Current state name.
    #' @return String.
    state = function() private$current$name,
    #' @description Apply an event by name ("pay", "ship", "deliver", "cancel").
    #' @param event Event name.
    #' @return New state name. On an invalid event, errors with class
    #'   `invalid_transition_error` and the state is unchanged.
    handle = function(event) {
      if (!event %in% c("pay", "ship", "deliver", "cancel")) {
        stop(errorCondition(sprintf("unknown event '%s'", event), class = "invalid_transition_error"))
      }
      # Compute the next state first and assign only on success: if the
      # state object stops, the assignment never happens.
      nxt <- private$current[[event]](self)
      private$current <- nxt
      private$log <- c(private$log, nxt$name)
      nxt$name
    },
    #' @description Shortcut for handle("pay").
    #' @return New state name.
    pay = function() self$handle("pay"),
    #' @description Shortcut for handle("ship").
    #' @return New state name.
    ship = function() self$handle("ship"),
    #' @description Shortcut for handle("deliver").
    #' @return New state name.
    deliver = function() self$handle("deliver"),
    #' @description Shortcut for handle("cancel").
    #' @return New state name.
    cancel = function() self$handle("cancel"),
    #' @description States visited so far, oldest first.
    #' @return Character vector.
    history = function() private$log,
    #' @description Memento support for undo: jump back to a saved state.
    #'   Only meant for an undo mechanism (see the Command integration test),
    #'   never as a way to skip business rules.
    #' @param state_name Name returned earlier by state().
    #' @return The order, invisibly.
    restore = function(state_name) {
      private$current <- order_state_from_name(state_name)
      private$log <- c(private$log, state_name)
      invisible(self)
    }
  ),
  private = list(current = NULL, log = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the State lesson: runs only when this file is executed.
#'
#' Walks an Order through its lifecycle (each state object decides the next
#' state) and shows that a rejected event leaves the state unchanged.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/state/state.R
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

  cat("== State ==\n")
  order <- Order$new("ord-42")
  show("Order$new('ord-42')$state()", order$state())
  show("pay()", order$pay())
  show("ship()", order$ship())
  # SHIPPED has no cancel(): the base class rejects it and the state stays.
  show("cancel() while SHIPPED", attempt(order$cancel()))
  show("state() after the rejected cancel", order$state())
  show("deliver()", order$deliver())
  show("history()", order$history())
  other <- Order$new("ord-43")
  other$cancel()
  show("Order$new('ord-43'), cancel()", other$state())
  show("pay() a cancelled order", attempt(other$pay()))
  show("handle('refund')", attempt(other$handle("refund")))
})
