# datastructures/stack/stack.R
#
# LIFO stack backed by an R list that doubles when full.
#
# Invariants: 0 <= count <= length(slots); the top of the stack is
# slots[[count]]; slots after `count` are unused (NULL).
#
# Writes use "detach, modify, re-attach" so R updates the list in place;
# see the performance note in datastructures/array/dynamic_array.R.
#
# Author: Animesh Kumar Dubey

#' Last-in, first-out stack.
#'
#' Complexity: `push` amortised O(1) (doubling); `pop`, `peek`, `size`,
#' `is_empty` O(1).
#'
#' @examples
#' s <- Stack$new()
#' s$push(1); s$push(2)
#' s$pop()   # 2
#' s$peek()  # 1
Stack <- R6::R6Class("Stack",
  public = list(
    #' @description Create an empty stack.
    initialize = function() {
      private$slots <- vector("list", 4L)
      private$count <- 0L
    },

    #' @description Put `x` on top. Amortised O(1).
    #' @param x Any value.
    #' @return NULL, invisibly.
    push = function(x) {
      if (private$count == length(private$slots)) {
        # Doubling (not +1) keeps the total copying cost linear overall.
        bigger <- vector("list", 2L * length(private$slots))
        bigger[seq_len(private$count)] <- private$slots
        private$slots <- bigger
      }
      private$count <- private$count + 1L
      private$write_slot(private$count, x)
      invisible(NULL)
    },

    #' @description Remove and return the top value. O(1).
    #' @return The top value; `tutorial_empty_error` when empty.
    pop = function() {
      if (private$count == 0L) raise_empty_error("pop")
      value <- private$slots[[private$count]]
      private$write_slot(private$count, NULL)  # let the GC reclaim it
      private$count <- private$count - 1L
      value
    },

    #' @description Top value without removing it. O(1).
    #' @return The top value; `tutorial_empty_error` when empty.
    peek = function() {
      if (private$count == 0L) raise_empty_error("peek")
      private$slots[[private$count]]
    },

    #' @description Number of values. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Whether the stack holds no values. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$count == 0L
  ),

  private = list(
    slots = NULL,
    count = 0L,

    # O(1) single-slot write (single bracket so NULL is stored, not deleted).
    write_slot = function(pos, x) {
      # force() first: arguments are evaluated lazily, and `pos` may be an
      # expression such as private$position(...) that reads private$slots,
      # which is NULL while detached.
      force(pos)
      force(x)
      slots <- private$slots
      private$slots <- NULL
      slots[pos] <- list(x)
      private$slots <- slots
    }
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: push, peek and pop (LIFO), with the empty-stack error.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/stack/stack.R
#'
#' The block runs only when Rscript executes this file as a script, where
#' `sys.nframe()` is 0. load_all.R, run_tests.R and
#' dsa_r_check_unique_names() source the file from inside a function
#' (`sys.nframe() > 0`), so for them it does nothing; the demo's helpers live
#' inside local() so it adds no top-level names either.
if (sys.nframe() == 0L) {
  # Load every lesson the way the tests do. source() runs at top level so
  # that load_all.R can find its own folder from the path it was given.
  source(local({
    script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)[[1L]]
    dir <- dirname(normalizePath(sub("^--file=", "", script)))
    while (!file.exists(file.path(dir, "load_all.R"))) {
      if (identical(dirname(dir), dir)) stop("cannot find load_all.R above ", script)
      dir <- dirname(dir)
    }
    file.path(dir, "load_all.R")
  }))
  local({
    # fmt(): one value as text; vectors and lists in [..], strings quoted.
    fmt <- function(x) {
      if (is.null(x)) return("NULL")
      if (is.environment(x)) return(paste0("<", class(x)[[1L]], ">"))
      if (is.list(x)) return(paste0("[", paste(vapply(x, fmt, ""), collapse = ", "), "]"))
      text <- if (is.character(x)) sprintf("\"%s\"", x) else
        vapply(x, function(v) format(v, scientific = FALSE, digits = 10), "")
      if (length(x) == 1L) text else paste0("[", paste(text, collapse = ", "), "]")
    }
    # show(): print "label -> value"; a tutorial error is caught and printed,
    # so the demo can show an error path and keep going.
    show <- function(label, expr) {
      value <- tryCatch(fmt(expr), tutorial_error = function(e) paste("error:", conditionMessage(e)))
      cat(label, " -> ", value, "\n", sep = "")
    }
    say <- function(...) cat(sprintf(...), "\n", sep = "")

    cat("== Stack ==\n")
    s <- Stack$new()
    for (ch in c("(", "[", "{")) s$push(ch)
    say("push (, [, { -> size %d", s$size())
    show("peek()", s$peek())
    show("pop()", s$pop())  # last in, first out
    show("pop()", s$pop())
    say("size %d, is_empty %s", s$size(), s$is_empty())
    show("pop()", s$pop())
    show("is_empty()", s$is_empty())  # edge case: back to empty
    show("pop() on empty", s$pop())   # error path
  })
}
