# Command pattern: turn each request ("append 'x'", "delete 3 chars") into an
# object with execute() and undo(). A CommandHistory (the invoker) runs
# commands and keeps two stacks so it can undo and redo them. The history
# knows nothing about text editing: any object with execute()/undo() works
# (see the integration test that drives an order state machine).
#
# Rules (fixtures/regression/command.json):
#   * executing a NEW command clears the redo stack (history has branched);
#   * undo/redo with an empty stack is a silent no-op.
#
# Author: Animesh Kumar Dubey

#' Receiver: a minimal text buffer the commands act on.
TextEditor <- R6::R6Class(
  "TextEditor",
  public = list(
    #' @field text Current buffer content.
    text = "",
    #' @description Append text at the end.
    #' @param s String.
    #' @return The editor, invisibly.
    append = function(s) {
      self$text <- paste0(self$text, s)
      invisible(self)
    },
    #' @description Delete up to n characters from the end.
    #' @param n Non-negative whole number; more than the length clears all.
    #' @return The deleted characters (string).
    delete_last = function(n) {
      len <- nchar(self$text)
      keep <- max(0, len - n)
      removed <- substr(self$text, keep + 1, len)
      self$text <- substr(self$text, 1, keep)
      removed
    }
  )
)

#' Command interface: execute() and undo().
Command <- R6::R6Class(
  "Command",
  public = list(
    #' @description Perform the action.
    execute = function() stop("execute() is abstract"),
    #' @description Reverse exactly what execute() did.
    undo = function() stop("undo() is abstract")
  )
)

#' Append text to an editor.
AppendCommand <- R6::R6Class(
  "AppendCommand",
  inherit = Command,
  public = list(
    #' @description Create the command (does not run it).
    #' @param editor TextEditor receiver.
    #' @param text Text to append.
    initialize = function(editor, text) {
      private$editor <- editor
      private$text <- text
    },
    #' @description Append the text.
    execute = function() private$editor$append(private$text),
    #' @description Remove the appended text again.
    undo = function() private$editor$delete_last(nchar(private$text))
  ),
  private = list(editor = NULL, text = NULL)
)

#' Delete n characters from the end of an editor.
#'
#' The command remembers what it actually removed (which may be fewer than
#' n characters), because undo must restore exactly that string.
DeleteCommand <- R6::R6Class(
  "DeleteCommand",
  inherit = Command,
  public = list(
    #' @description Create the command (does not run it).
    #' @param editor TextEditor receiver.
    #' @param n Characters to delete (whole number >= 0).
    initialize = function(editor, n) {
      if (!is.numeric(n) || length(n) != 1 || is.na(n) || n < 0 || n != floor(n)) {
        stop("n must be a non-negative whole number")
      }
      private$editor <- editor
      private$n <- n
    },
    #' @description Delete and remember the removed text.
    execute = function() private$removed <- private$editor$delete_last(private$n),
    #' @description Put the removed text back.
    undo = function() private$editor$append(private$removed)
  ),
  private = list(editor = NULL, n = 0, removed = "")
)

#' Invoker: runs commands and manages undo/redo stacks.
CommandHistory <- R6::R6Class(
  "CommandHistory",
  public = list(
    #' @description Execute a command and record it for undo.
    #'   If execute() fails, nothing is recorded and redo is kept.
    #' @param command Object with execute() and undo().
    #' @return The history, invisibly.
    execute = function(command) {
      command$execute()
      private$undo_stack[[length(private$undo_stack) + 1]] <- command
      private$redo_stack <- list() # a new action invalidates the redo branch
      invisible(self)
    },
    #' @description Undo the most recent command (no-op when none).
    #' @return TRUE if something was undone (invisibly).
    undo = function() {
      n <- length(private$undo_stack)
      if (n == 0) return(invisible(FALSE))
      command <- private$undo_stack[[n]]
      command$undo()
      private$undo_stack[[n]] <- NULL
      private$redo_stack[[length(private$redo_stack) + 1]] <- command
      invisible(TRUE)
    },
    #' @description Re-run the most recently undone command (no-op when none).
    #' @return TRUE if something was redone (invisibly).
    redo = function() {
      n <- length(private$redo_stack)
      if (n == 0) return(invisible(FALSE))
      command <- private$redo_stack[[n]]
      command$execute()
      private$redo_stack[[n]] <- NULL
      private$undo_stack[[length(private$undo_stack) + 1]] <- command
      invisible(TRUE)
    },
    #' @description Can undo() do anything?
    #' @return Logical.
    can_undo = function() length(private$undo_stack) > 0,
    #' @description Can redo() do anything?
    #' @return Logical.
    can_redo = function() length(private$redo_stack) > 0
  ),
  private = list(undo_stack = list(), redo_stack = list())
)
