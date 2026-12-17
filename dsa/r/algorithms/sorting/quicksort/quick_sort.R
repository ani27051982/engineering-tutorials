# algorithms/sorting/quicksort/quick_sort.R
#
# Quick sort: median-of-three pivot, three-way partition, recursion on the
# smaller side only.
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

#' Quick sort with median-of-three pivot and three-way partitioning.
#'
#' Average O(n log n), worst case O(n^2) (made very unlikely by the
#' median-of-three pivot), O(log n) extra space. Not stable.
#'
#' Two classic bugs are guarded against (see tests/regression):
#' * **sorted input**: always taking the first element as pivot makes every
#'   split 0 / n-1, giving O(n^2) time and n-deep recursion. Median-of-three
#'   picks the true middle of a sorted range.
#' * **deep recursion**: we recurse only into the *smaller* side and loop on
#'   the larger side, so the depth is at most log2(n) whatever the input.
#' Three-way partitioning (< pivot | == pivot | > pivot) also keeps inputs
#' with many duplicates at O(n log n) instead of O(n^2).
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' quick_sort(c(3, 1, 2, 3))  # 1 2 3 3
quick_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")  # our private working copy

  swap <- function(i, j) {
    tmp <- a[i]
    a[i] <<- a[j]
    a[j] <<- tmp
  }

  # Median of a[lo], a[mid], a[hi] (by value).
  median_of_three <- function(lo, hi) {
    mid <- lo + (hi - lo) %/% 2L
    x <- a[lo]; y <- a[mid]; z <- a[hi]
    if ((x <= y && y <= z) || (z <= y && y <= x)) return(y)
    if ((y <= x && x <= z) || (z <= x && x <= y)) return(x)
    z
  }

  sort_range <- function(lo, hi) {
    while (lo < hi) {
      pivot <- median_of_three(lo, hi)
      # Dutch national flag partition. Invariant during the scan:
      #   a[lo..lt-1] < pivot, a[lt..i-1] == pivot, a[gt+1..hi] > pivot.
      lt <- lo; i <- lo; gt <- hi
      while (i <= gt) {
        if (a[i] < pivot) {
          swap(lt, i); lt <- lt + 1L; i <- i + 1L
        } else if (a[i] > pivot) {
          swap(i, gt); gt <- gt - 1L
        } else {
          i <- i + 1L
        }
      }
      # Recurse on the smaller side, iterate on the larger one.
      if (lt - lo < hi - gt) {
        sort_range(lo, lt - 1L)
        lo <- gt + 1L
      } else {
        sort_range(gt + 1L, hi)
        hi <- lt - 1L
      }
    }
  }

  sort_range(1L, length(a))
  a
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Quick sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/quicksort/quick_sort.R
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

    cat("== Quick sort ==\n")
    show("quick_sort(3, 6, 1, 8, 1, 9, 2)", quick_sort(c(3, 6, 1, 8, 1, 9, 2)))
    show("quick_sort(c(2, 2, 1, 1)) (duplicates)", quick_sort(c(2, 2, 1, 1)))
    show("quick_sort(1:6) (already sorted)", quick_sort(1:6))
    show("quick_sort(6:1) (reversed)", quick_sort(6:1))
    show("quick_sort(numeric(0))", quick_sort(numeric(0)))  # edge case: empty in, empty out
    # Sorted input is the classic worst case; this one recurses on the smaller side only.
    show("quick_sort(1:10000) is sorted", !is.unsorted(quick_sort(1:10000)))
    show("quick_sort(c(3, NA))", quick_sort(c(3, NA)))  # error path
  })
}
