# Memento: save and restore an editor's state without exposing it.
#
#   * Editor is the originator: it creates snapshots of itself and is the only
#     code that can read them back.
#   * Snapshot is the memento. Its state is sealed behind a key: open(key)
#     returns the state only for the key it was sealed with, and only the
#     owning Editor holds that key (in a private field). A caretaker can store
#     and return a snapshot but cannot read it, and R6's locked objects stop
#     anyone from adding fields to it. As with every R6 class, a determined
#     caller could still dig into `.__enclos_env__`; the seal makes the rule
#     explicit and keeps honest code honest.
#   * History is the caretaker: a bounded undo stack that only pushes and pops.
#
# Rules (fixtures/regression/memento.json, contract designpatterns/contracts/gof2.md):
#   type(s) inserts at the cursor; move_to(pos) needs 0 <= pos <= nchar(text)
#   (`invalid_position_error`); backspace(n) deletes up to n characters before
#   the cursor (`invalid_count_error` for n < 0); restoring another editor's
#   snapshot raises `foreign_snapshot_error`; History(max_size < 1) raises
#   `invalid_max_size_error`; push drops the OLDEST snapshot when full; pop on
#   an empty history raises `empty_history_error`.
#
# Author: Animesh Kumar Dubey

#' Check a whole-number scalar, raising a condition of `class` otherwise.
#' @param x Value to check.
#' @param what Name for the message.
#' @param class Condition class.
#' @param min Smallest allowed value.
memento_check_whole <- function(x, what, class, min = 0) {
  if (!is.numeric(x) || length(x) != 1 || is.na(x) || x != floor(x) || x < min) {
    stop(errorCondition(sprintf("%s must be a whole number >= %d: %s", what, min, format(x)), class = class))
  }
}

#' An opaque, sealed record of an editor's text and cursor.
Snapshot <- R6::R6Class(
  "Snapshot",
  public = list(
    #' @description Seal `text` and `cursor` with `key`. Only Editor$save() should call this.
    #' @param key The owning editor's private key (an environment).
    #' @param text Text at save time (R strings are values: later edits cannot reach it).
    #' @param cursor Cursor at save time.
    initialize = function(key, text, cursor) {
      private$key <- key
      private$state <- list(text = text, cursor = cursor)
    },
    #' @description Unseal the state.
    #' @param key The key to try.
    #' @return The state list, or NULL when `key` is not the sealing key.
    open = function(key) if (identical(key, private$key)) private$state else NULL,
    #' @description Print without revealing the contents.
    #' @param ... Ignored.
    print = function(...) {
      cat("<Snapshot>\n")
      invisible(self)
    }
  ),
  private = list(key = NULL, state = NULL)
)

#' The originator: a text buffer with a cursor (positions count characters).
Editor <- R6::R6Class(
  "Editor",
  public = list(
    #' @description An empty editor with the cursor at 0.
    initialize = function() {
      # A fresh environment is a unique, unforgeable key: identical() on
      # environments compares identity, and nobody else can get this one.
      private$key <- new.env(parent = emptyenv())
    },
    #' @description Current text.
    #' @return String.
    text = function() private$buffer,
    #' @description Cursor position (0 = before the first character).
    #' @return Number.
    cursor = function() private$pos,
    #' @description Insert `s` at the cursor and move the cursor past it.
    #' @param s String.
    #' @return The editor, invisibly.
    type = function(s) {
      private$buffer <- paste0(private$before(private$pos), s, private$after(private$pos))
      private$pos <- private$pos + nchar(s)
      invisible(self)
    },
    #' @description Put the cursor at `position` (0..nchar(text)).
    #' @param position Whole number.
    #' @return The editor, invisibly.
    move_to = function(position) {
      memento_check_whole(position, "position", "invalid_position_error")
      if (position > nchar(private$buffer)) {
        stop(errorCondition(sprintf("position %s is outside 0..%d", format(position), nchar(private$buffer)),
                            class = "invalid_position_error"))
      }
      private$pos <- position
      invisible(self)
    },
    #' @description Delete up to `count` characters before the cursor.
    #' @param count Whole number >= 0.
    #' @return The editor, invisibly.
    backspace = function(count) {
      memento_check_whole(count, "count", "invalid_count_error")
      start <- max(0, private$pos - count)
      private$buffer <- paste0(private$before(start), private$after(private$pos))
      private$pos <- start
      invisible(self)
    },
    #' @description Capture text and cursor.
    #' @return A sealed Snapshot.
    save = function() Snapshot$new(private$key, private$buffer, private$pos),
    #' @description Put text and cursor back exactly as they were.
    #' @param snapshot A Snapshot from this editor.
    #' @return The editor, invisibly.
    restore = function(snapshot) {
      state <- if (inherits(snapshot, "Snapshot")) snapshot$open(private$key) else NULL
      if (is.null(state)) {
        stop(errorCondition("snapshot belongs to a different editor", class = "foreign_snapshot_error"))
      }
      private$buffer <- state$text
      private$pos <- state$cursor
      invisible(self)
    }
  ),
  private = list(
    key = NULL, buffer = "", pos = 0,
    # The first `n` characters, and everything after the first `n`.
    before = function(n) substr(private$buffer, 1, n),
    after = function(n) substr(private$buffer, n + 1, nchar(private$buffer))
  )
)

#' The caretaker: a bounded undo stack. It stores and returns snapshots but
#' never looks inside them (it only pushes and pops), so it works for any
#' originator.
History <- R6::R6Class(
  "History",
  public = list(
    #' @description Keep at most `max_size` snapshots.
    #' @param max_size Whole number >= 1, else `invalid_max_size_error`.
    initialize = function(max_size) {
      memento_check_whole(max_size, "max_size", "invalid_max_size_error", min = 1)
      private$max_size <- max_size
    },
    #' @description Store a snapshot; when full, forget the OLDEST one.
    #' @param snapshot Anything (typically a Snapshot).
    #' @return The history, invisibly.
    push = function(snapshot) {
      private$stack[[length(private$stack) + 1]] <- snapshot
      if (length(private$stack) > private$max_size) private$stack <- private$stack[-1]
      invisible(self)
    },
    #' @description Remove and return the newest snapshot.
    #' @return The snapshot; `empty_history_error` when nothing is saved.
    pop = function() {
      n <- length(private$stack)
      if (n == 0) {
        stop(errorCondition("nothing to restore: the history is empty", class = "empty_history_error"))
      }
      top <- private$stack[[n]]
      private$stack <- private$stack[-n]
      top
    },
    #' @description How many snapshots are stored.
    #' @return Integer.
    size = function() length(private$stack),
    #' @description Is nothing stored?
    #' @return Logical.
    is_empty = function() length(private$stack) == 0
  ),
  private = list(stack = list(), max_size = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Memento lesson: runs only when this file is executed.
#'
#' Edits text, saves sealed snapshots in a bounded History and undoes back to
#' them; shows that snapshots cannot be read or restored by another editor.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/memento/memento.R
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

  cat("== Memento ==\n")
  editor <- Editor$new()
  history <- History$new(max_size = 2)
  state <- function() sprintf("text='%s' cursor=%d", editor$text(), editor$cursor())
  editor$type("Hello")
  history$push(editor$save())
  editor$type(" world")
  history$push(editor$save())
  show("type('Hello'), save, type(' world'), save", state())
  editor$move_to(5)$type(",")
  show("move_to(5), type(',')", state())
  editor$backspace(3)
  show("backspace(3)", state())
  editor$restore(history$pop())
  show("restore(history$pop())", state())
  editor$restore(history$pop())
  show("restore(history$pop())", state())
  # The caretaker can hold a snapshot but cannot read it without the key.
  snap <- editor$save()
  show("is.null(snapshot$open(NULL)) (wrong key)", is.null(snap$open(NULL)))
  # Edge case: a full History drops the OLDEST snapshot.
  small <- History$new(max_size = 1)
  small$push(editor$save()); small$push(editor$save())
  show("History(max_size = 1) after two pushes, size()", small$size())
  show("history$pop() on empty", attempt(history$pop()))
  show("another Editor restores our snapshot", attempt(Editor$new()$restore(snap)))
  show("move_to(99)", attempt(editor$move_to(99)))
})
