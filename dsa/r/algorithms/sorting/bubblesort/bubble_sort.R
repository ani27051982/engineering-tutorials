# algorithms/sorting/bubblesort/bubble_sort.R
#
# Bubble sort: sweep left to right swapping adjacent pairs that are out of
# order; after each pass the largest remaining value has "bubbled" to the end.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Both public functions share one routine, `core_bubble_sort_order()`, which
# sorts a vector of keys and carries along each key's ORIGINAL POSITION. The
# numeric version returns the sorted keys; the record version returns the
# records in the order of those positions.
#
# Author: Animesh Kumar Dubey

#' Bubble-sort a key vector, carrying each key's original position.
#'
#' Invariant: after pass p, the last p positions hold the p largest keys in
#' their final order, so each pass can stop one place earlier. A pass with no
#' swap proves the rest is sorted and ends the sort (the early exit that makes
#' the best case O(n)). Only a STRICTLY smaller right neighbour is swapped, so
#' equal keys never pass each other: the sort is stable.
#'
#' @param keys Numeric vector of keys.
#' @param on_pass NULL, or a function of no arguments called after every pass
#'   (lets a test count passes).
#' @return Integer vector `pos` such that `keys[pos]` is sorted, stably.
#' @keywords internal
core_bubble_sort_order <- function(keys, on_pass = NULL) {
  pos <- seq_along(keys)
  end <- length(keys)
  while (end > 1L) {
    swapped <- FALSE
    for (i in seq_len(end - 1L)) {
      if (keys[i + 1L] < keys[i]) {
        # Swap the keys and, in step, their original positions.
        keys[c(i, i + 1L)] <- keys[c(i + 1L, i)]
        pos[c(i, i + 1L)] <- pos[c(i + 1L, i)]
        swapped <- TRUE
      }
    }
    if (!is.null(on_pass)) on_pass()
    if (!swapped) break  # no swap: already sorted, stop early
    end <- end - 1L      # the maximum of keys[1..end] is now at `end`
  }
  pos
}

#' Bubble sort.
#'
#' Repeatedly swaps adjacent out-of-order pairs; stops after the first pass
#' without a swap. Stable. O(n^2) comparisons and swaps in the worst and
#' average case, O(n) on already sorted input (one pass), O(1) extra space
#' (apart from the position vector shared with the record version).
#'
#' @param xs Numeric vector.
#' @param on_pass Optional function called after every pass (for tests and
#'   for watching the algorithm work).
#' @return A new sorted numeric vector.
#' @examples
#' bubble_sort(c(5, 1, 4, 2, 8))  # 1 2 4 5 8
bubble_sort <- function(xs, on_pass = NULL) {
  a <- as_numeric_vector(xs, "sort input")
  a[core_bubble_sort_order(a, on_pass)]
}

#' Bubble sort of records by a numeric key (stable).
#'
#' Orders by `key(record)` only; records with equal keys keep their input
#' order. Same complexity as `bubble_sort()` plus O(n) to read the keys.
#'
#' @param records List of records, e.g. `list(list(2, "a"), list(1, "b"))`.
#' @param key Function returning a record's numeric key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' bubble_sort_by_key(list(list(2, "x"), list(1, "y"), list(2, "z")))  # (1,y) (2,x) (2,z)
bubble_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key)
  as.list(records)[core_bubble_sort_order(keys)]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Bubble sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/bubblesort/bubble_sort.R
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

    cat("== Bubble sort ==\n")
    show("bubble_sort(5, 1, 4, 2, 8)", bubble_sort(c(5, 1, 4, 2, 8)))
    show("bubble_sort(c(2, 2, 1, 1)) (duplicates)", bubble_sort(c(2, 2, 1, 1)))
    show("bubble_sort(1:6) (already sorted)", bubble_sort(1:6))
    show("bubble_sort(6:1) (reversed)", bubble_sort(6:1))
    show("bubble_sort(numeric(0))", bubble_sort(numeric(0)))  # edge case: empty in, empty out
    passes <- 0
    bubble_sort(1:10, on_pass = function() passes <<- passes + 1)
    # The early exit: a pass with no swap ends the sort.
    show("passes for sorted 1:10", passes)
    records <- list(list(2, "x"), list(1, "y"), list(2, "z"))
    # Stable: the two records with key 2 keep their input order (x before z).
    show("bubble_sort_by_key((2,x), (1,y), (2,z))", bubble_sort_by_key(records))
    show("bubble_sort(c(3, NA))", bubble_sort(c(3, NA)))  # error path
  })
}
