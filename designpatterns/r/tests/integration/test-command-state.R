# Integration 4: Command objects drive the order State machine, and the
# generic CommandHistory gives undo/redo of business events for free.
#
# Author: Animesh Kumar Dubey

#' Command that applies one event to an Order, remembering the previous state
#' (a memento) so undo() can restore it.
OrderEventCommand <- R6::R6Class("OrderEventCommand", inherit = Command, public = list(
  initialize = function(order, event) {
    private$order <- order
    private$event <- event
  },
  execute = function() {
    before <- private$order$state()
    private$order$handle(event = private$event) # errors leave state unchanged
    private$before <- before
  },
  undo = function() private$order$restore(private$before)
), private = list(order = NULL, event = NULL, before = NULL))

test_that("commands move the order through its lifecycle", {
  order <- Order$new("o-42")
  history <- CommandHistory$new()
  for (e in c("pay", "ship")) history$execute(OrderEventCommand$new(order, e))
  expect_equal(order$state(), "SHIPPED")
})

test_that("undo walks the state back and redo re-applies", {
  order <- Order$new()
  history <- CommandHistory$new()
  history$execute(OrderEventCommand$new(order, "pay"))
  history$execute(OrderEventCommand$new(order, "ship"))
  history$undo()
  expect_equal(order$state(), "PAID")
  history$undo()
  expect_equal(order$state(), "NEW")
  history$redo()
  expect_equal(order$state(), "PAID")
})

test_that("an invalid event is not recorded and changes nothing", {
  order <- Order$new()
  history <- CommandHistory$new()
  expect_error(history$execute(OrderEventCommand$new(order, "deliver")), class = "invalid_transition_error")
  expect_equal(order$state(), "NEW")
  expect_false(history$can_undo())
})

test_that("after undo, a different event branches history and clears redo", {
  order <- Order$new()
  history <- CommandHistory$new()
  history$execute(OrderEventCommand$new(order, "pay"))
  history$undo()
  history$execute(OrderEventCommand$new(order, "cancel"))
  expect_equal(order$state(), "CANCELLED")
  expect_false(history$can_redo())
  history$undo()
  expect_equal(order$state(), "NEW")
})

test_that("text editing and order commands share one history", {
  order <- Order$new()
  editor <- TextEditor$new()
  history <- CommandHistory$new()
  history$execute(AppendCommand$new(editor, "paid"))
  history$execute(OrderEventCommand$new(order, "pay"))
  history$undo()
  history$undo()
  expect_equal(c(editor$text, order$state()), c("", "NEW"))
})
