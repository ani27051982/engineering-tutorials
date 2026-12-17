# datastructures/heap/binary_heap.R
#
# Array-backed binary heap, shared by MinHeap, MaxHeap and PriorityQueue.
#
# The tree is stored level by level in one list, so no node objects or links
# are needed. The list has spare room at the end (it doubles when full, like
# DynamicArray), and `count` says how many slots are in use: shrinking an R
# list by one element would copy all of it, turning an O(log n) pop into O(n). With 0-based positions (as in every textbook):
#   children of i are 2i + 1 and 2i + 2, the parent of i is (i - 1) %/% 2.
# The R list is 1-based, so position i is stored at items[[i + 1]].
#
# Invariant (the HEAP PROPERTY): no item comes before its parent, where
# "comes before" is the `before(a, b)` function given to the constructor
# (`a < b` for a min-heap, `a > b` for a max-heap). Hence the root is always
# the item that comes first. Nothing is said about siblings: a heap is only
# partially ordered, which is why push and pop are O(log n) instead of O(n).
#
# The sifts work on a LOCAL copy of the list (detached from the object) so
# each swap is an O(1) in-place write; see the copy-on-modify note in
# datastructures/array/dynamic_array.R.
#
# Author: Animesh Kumar Dubey

#' Binary heap ordered by a comparison function (the parent of MinHeap and MaxHeap).
#'
#' Complexity: `push`, `pop` O(log n); `peek`, `size`, `is_empty` O(1);
#' `heapify` O(n) (bottom-up); `drain` O(n log n).
#'
#' @examples
#' h <- BinaryHeap$new(function(a, b) nchar(a) < nchar(b))  # shortest string first
#' h$push("ccc"); h$push("a"); h$push("bb")
#' h$pop()  # "a"
BinaryHeap <- R6::R6Class("BinaryHeap",
  public = list(
    #' @description Create an empty heap.
    #' @param before Function `(a, b)` returning TRUE when `a` must come out before `b`.
    initialize = function(before) {
      if (!is.function(before)) raise_value_error("before must be a function (a, b) -> TRUE/FALSE")
      private$before <- before
      private$items <- vector("list", 4L)
      private$count <- 0L
    },

    #' @description Add an item: append it as the last leaf, then sift it up. O(log n).
    #' @param x The item.
    #' @return NULL, invisibly.
    push = function(x) {
      x <- private$check_item(x)
      items <- private$items
      private$items <- NULL
      if (private$count == length(items)) length(items) <- 2L * length(items)  # amortised O(1) growth
      private$count <- private$count + 1L
      items[private$count] <- list(x)
      private$items <- private$sift_up(items, private$count - 1L)
      invisible(NULL)
    },

    #' @description Remove and return the first item: move the last leaf to the
    #'   root and sift it down. O(log n).
    #' @return The item that comes first; `tutorial_empty_error` when empty.
    pop = function() {
      n <- private$count
      if (n == 0L) raise_empty_error("pop")
      items <- private$items
      private$items <- NULL
      top <- items[[1L]]
      items[1L] <- items[n]        # the last leaf becomes the root ...
      items[n] <- list(NULL)       # ... and its old slot is released
      private$count <- n - 1L
      # With one item the heap is now empty: sifting would touch a slot
      # that is no longer part of the heap, so skip it.
      if (private$count > 0L) items <- private$sift_down(items, 0L)
      private$items <- items
      top
    },

    #' @description The first item without removing it. O(1).
    #' @return The root item; `tutorial_empty_error` when empty.
    peek = function() {
      if (private$count == 0L) raise_empty_error("peek")
      private$items[[1L]]
    },

    #' @description Replace the contents with `xs`, built bottom-up in O(n):
    #'   sift down every internal node from position n/2 - 1 back to 0. Most
    #'   nodes are near the bottom and sift only a level or two, which is why
    #'   this beats n pushes (O(n log n)).
    #' @param xs A vector or list of items.
    #' @return NULL, invisibly.
    heapify = function(xs) {
      items <- lapply(as.list(xs), private$check_item)
      private$items <- NULL
      private$count <- length(items)
      for (i in rev(seq_len(length(items) %/% 2L)) - 1L) items <- private$sift_down(items, i)
      if (length(items) == 0L) items <- vector("list", 4L)
      private$items <- items
      invisible(NULL)
    },

    #' @description Pop everything, in pop order; the heap is empty afterwards. O(n log n).
    #' @return A list of items (empty list for an empty heap).
    drain = function() {
      out <- vector("list", private$count)
      for (k in seq_along(out)) out[k] <- list(self$pop())
      out
    },

    #' @description Number of items. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Whether the heap is empty. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$count == 0L
  ),

  private = list(
    items = NULL,
    count = 0L,
    before = NULL,

    # Hook for subclasses: validate (and possibly convert) an item.
    check_item = function(x) x,

    # Move the item at 0-based position i up while it comes before its parent.
    sift_up = function(items, i) {
      while (i > 0L) {
        parent <- (i - 1L) %/% 2L
        if (!isTRUE(private$before(items[[i + 1L]], items[[parent + 1L]]))) break
        tmp <- items[[i + 1L]]
        items[[i + 1L]] <- items[[parent + 1L]]
        items[[parent + 1L]] <- tmp
        i <- parent
      }
      items
    },

    # Move the item at 0-based position i down, always swapping with the child
    # that comes FIRST (the smaller child in a min-heap). Swapping with the
    # other child would put a larger item above a smaller one.
    sift_down = function(items, i) {
      n <- private$count
      repeat {
        best <- i
        left <- 2L * i + 1L
        right <- left + 1L
        if (left < n && isTRUE(private$before(items[[left + 1L]], items[[best + 1L]]))) best <- left
        if (right < n && isTRUE(private$before(items[[right + 1L]], items[[best + 1L]]))) best <- right
        if (best == i) break
        tmp <- items[[i + 1L]]
        items[[i + 1L]] <- items[[best + 1L]]
        items[[best + 1L]] <- tmp
        i <- best
      }
      items
    }
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: MinHeap, MaxHeap, the stable PriorityQueue and BinaryHeap with a custom order.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/heap/binary_heap.R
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

    cat("== Heaps (min-heap, max-heap, priority queue) ==\n")
    h <- MinHeap$new()
    h$heapify(c(5, 2, 8, 1))  # bottom-up build: O(n), not n pushes
    say("min: heapify(5, 2, 8, 1) -> peek %s, size %d", fmt(h$peek()), h$size())
    show("min: pop()", h$pop())
    h$push(0)
    show("min: push(0) then drain()", h$drain())

    mx <- MaxHeap$new()
    for (x in c(3, 9, 4)) mx$push(x)
    show("max: push 3, 9, 4 then pop()", mx$pop())

    pq <- PriorityQueue$new()
    pq$push(2, "write"); pq$push(1, "plan"); pq$push(2, "test")
    show("pq: pop()", pq$pop())
    # Equal priorities come out in insertion order (a sequence number breaks ties).
    show("pq: drain()", pq$drain())

    # The shared engine takes any "comes out first" rule: here, shortest word.
    by_length <- BinaryHeap$new(function(a, b) nchar(a) < nchar(b))
    for (w in c("heap", "a", "tree")) by_length$push(w)
    show("custom: push heap, a, tree then pop()", by_length$pop())
    show("min: is_empty() after drain", h$is_empty())  # edge case
    show("min: pop() on empty", h$pop())              # error path
    show("min: push(\"x\")", h$push("x"))             # error path
  })
}
