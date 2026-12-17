# algorithms/sorting/heapsort/heap_sort.R
#
# Heap sort: build a max-heap inside the vector, then move the maximum to
# the end again and again.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# R note on in-place algorithms: a helper that receives a vector, changes one
# element and returns it copies the whole vector on every call. So the
# working vector `a` stays a local of the outer function and the nested
# helpers write to it with `<<-` (super-assignment); R then updates `a` in
# place, so a swap is O(1).
#
# Author: Animesh Kumar Dubey

#' Heap sort.
#'
#' Builds a max-heap in the vector itself, then repeatedly swaps the maximum
#' to the end and restores the heap on the shrunken prefix. O(n log n) in
#' every case, O(1) extra space, not stable.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' heap_sort(c(4, 10, 3, 5, 1))  # 1 3 4 5 10
heap_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  n <- length(a)

  swap <- function(i, j) {
    tmp <- a[i]
    a[i] <<- a[j]
    a[j] <<- tmp
  }

  # Push a[root] down until both children are smaller (1-based heap:
  # the children of i are 2i and 2i + 1). Only a[1..end] belongs to the heap.
  sift_down <- function(root, end) {
    repeat {
      child <- 2L * root
      if (child > end) return(invisible(NULL))
      if (child + 1L <= end && a[child + 1L] > a[child]) child <- child + 1L
      if (a[root] >= a[child]) return(invisible(NULL))
      swap(root, child)
      root <- child
    }
  }

  if (n > 1L) {
    for (start in (n %/% 2L):1L) sift_down(start, n)  # heapify, O(n)
    for (end in n:2L) {
      swap(1L, end)          # move the current maximum to its final place
      sift_down(1L, end - 1L)
    }
  }
  a
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Heap sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/heapsort/heap_sort.R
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

    cat("== Heap sort ==\n")
    show("heap_sort(4, 10, 3, 5, 1)", heap_sort(c(4, 10, 3, 5, 1)))
    show("heap_sort(c(2, 2, 1, 1)) (duplicates)", heap_sort(c(2, 2, 1, 1)))
    show("heap_sort(1:6) (already sorted)", heap_sort(1:6))
    show("heap_sort(6:1) (reversed)", heap_sort(6:1))
    show("heap_sort(numeric(0))", heap_sort(numeric(0)))  # edge case: empty in, empty out

    show("heap_sort(c(3, NA))", heap_sort(c(3, NA)))  # error path
  })
}
