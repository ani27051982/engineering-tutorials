# Integration: the Command lesson's CommandHistory driving snapshot-based
# commands on the Memento lesson's Editor. Each command saves a memento before
# it runs and its undo() restores it, so no edit needs a hand-written inverse;
# redo simply runs the command again.
#
# Author: Animesh Kumar Dubey

SnapshotCommand <- R6::R6Class("SnapshotCommand", inherit = Command, public = list(
  initialize = function(editor, apply) {
    private$editor <- editor
    private$apply <- apply
  },
  execute = function() {
    before <- private$editor$save()
    private$apply(private$editor) # an error here leaves nothing recorded
    private$before <- before
  },
  undo = function() private$editor$restore(private$before)
), private = list(editor = NULL, apply = NULL, before = NULL))

type_cmd <- function(e, s) { force(s); SnapshotCommand$new(e, function(ed) ed$type(s)) }
move_cmd <- function(e, p) { force(p); SnapshotCommand$new(e, function(ed) ed$move_to(p)) }
backspace_cmd <- function(e, n) { force(n); SnapshotCommand$new(e, function(ed) ed$backspace(n)) }

expect_editor <- function(e, text, cursor) {
  expect_equal(e$text(), text)
  expect_equal(e$cursor(), cursor)
}

test_that("CommandHistory undoes and redoes through snapshots", {
  e <- Editor$new()
  h <- CommandHistory$new()
  h$execute(type_cmd(e, "world"))
  h$execute(move_cmd(e, 0))
  h$execute(type_cmd(e, "hello "))
  expect_editor(e, "hello world", 6)
  h$undo()
  expect_editor(e, "world", 0)
  h$undo()
  expect_editor(e, "world", 5)
  h$redo()
  h$redo()
  expect_editor(e, "hello world", 6)
})

test_that("a failed command is not recorded and the editor is unchanged", {
  e <- Editor$new()
  h <- CommandHistory$new()
  h$execute(type_cmd(e, "abc"))
  expect_error(h$execute(move_cmd(e, 99)), class = "invalid_position_error")
  expect_editor(e, "abc", 3)
  h$undo()
  expect_editor(e, "", 0)
  expect_false(h$can_undo())
})

test_that("backspace past the start is undone exactly", {
  e <- Editor$new()
  h <- CommandHistory$new()
  h$execute(type_cmd(e, "abc"))
  h$execute(move_cmd(e, 2))
  h$execute(backspace_cmd(e, 10))
  expect_editor(e, "c", 0)
  h$undo()
  expect_editor(e, "abc", 2)
})
