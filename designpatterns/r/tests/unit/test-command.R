# Unit tests: Command (text editor with undo/redo).
#
# Author: Animesh Kumar Dubey

#' Fresh editor and history.
setup_editor <- function() list(editor = TextEditor$new(), history = CommandHistory$new())

test_that("append and delete commands change the text", {
  s <- setup_editor()
  s$history$execute(AppendCommand$new(s$editor, "Hello"))
  s$history$execute(DeleteCommand$new(s$editor, 2))
  expect_equal(s$editor$text, "Hel")
})

test_that("undo reverses commands in LIFO order", {
  s <- setup_editor()
  s$history$execute(AppendCommand$new(s$editor, "ab"))
  s$history$execute(AppendCommand$new(s$editor, "cd"))
  s$history$undo()
  expect_equal(s$editor$text, "ab")
  s$history$undo()
  expect_equal(s$editor$text, "")
})

test_that("delete remembers exactly what it removed", {
  s <- setup_editor()
  s$history$execute(AppendCommand$new(s$editor, "abc"))
  s$history$execute(DeleteCommand$new(s$editor, 10))
  expect_equal(s$editor$text, "")
  s$history$undo()
  expect_equal(s$editor$text, "abc")
})

test_that("redo re-applies and a new command clears redo", {
  s <- setup_editor()
  s$history$execute(AppendCommand$new(s$editor, "x"))
  s$history$undo()
  expect_true(s$history$can_redo())
  s$history$redo()
  expect_equal(s$editor$text, "x")
  s$history$undo()
  s$history$execute(AppendCommand$new(s$editor, "y"))
  expect_false(s$history$can_redo())
  expect_false(s$history$redo())
  expect_equal(s$editor$text, "y")
})

test_that("undo and redo on empty history are no-ops", {
  s <- setup_editor()
  expect_false(s$history$undo())
  expect_false(s$history$redo())
  expect_equal(s$editor$text, "")
})

test_that("invalid delete count is rejected at construction", {
  expect_error(DeleteCommand$new(TextEditor$new(), -1), "non-negative")
})

test_that("a failing command is not recorded", {
  history <- CommandHistory$new()
  Broken <- R6::R6Class("Broken", inherit = Command, public = list(execute = function() stop("nope")))
  expect_error(history$execute(Broken$new()), "nope")
  expect_false(history$can_undo())
})

test_that("a command whose undo or redo fails stays in the history", {
  history <- CommandHistory$new()
  Flaky <- R6::R6Class("Flaky", inherit = Command, public = list(
    broken = FALSE,
    execute = function() if (self$broken) stop("disk full"),
    undo = function() if (self$broken) stop("disk full")
  ))
  flaky <- Flaky$new()
  history$execute(flaky)
  flaky$broken <- TRUE
  expect_error(history$undo(), "disk full")
  expect_true(history$can_undo())
  expect_false(history$can_redo())
  flaky$broken <- FALSE
  expect_true(history$undo())
  flaky$broken <- TRUE
  expect_error(history$redo(), "disk full")
  expect_true(history$can_redo())
  expect_false(history$can_undo())
  flaky$broken <- FALSE
  expect_true(history$redo())
})
