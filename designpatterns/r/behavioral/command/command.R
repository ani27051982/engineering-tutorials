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

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Command lesson: runs only when this file is executed.
#'
#' Runs editor commands through a CommandHistory, undoes and redoes them, and
#' shows that a new command clears the redo stack.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/command/command.R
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

  cat("== Command ==\n")
  editor <- TextEditor$new()
  quoted <- function() sprintf("'%s'", editor$text) # quotes make spaces and "" visible
  history <- CommandHistory$new()
  history$execute(AppendCommand$new(editor, "Hello"))
  history$execute(AppendCommand$new(editor, ", world"))
  show("append 'Hello', append ', world'", quoted())
  history$execute(DeleteCommand$new(editor, 5))
  show("delete 5", quoted())
  history$undo()
  show("undo", quoted())
  history$undo()
  show("undo", quoted())
  history$redo()
  show("redo", quoted())
  # A new command after an undo starts a new branch: the old redo is gone.
  history$undo()
  history$execute(AppendCommand$new(editor, "!"))
  show("undo, then append '!'; can_redo()", c(quoted(), history$can_redo()))
  # Edge case: undo past the beginning is a silent no-op that returns FALSE.
  history$undo(); history$undo()
  show("undo twice more; text / third undo() result", c(quoted(), history$undo()))
  show("DeleteCommand$new(editor, -1)", attempt(DeleteCommand$new(editor, -1)))
})
