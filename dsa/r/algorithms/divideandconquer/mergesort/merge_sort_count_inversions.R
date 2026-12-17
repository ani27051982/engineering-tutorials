# algorithms/divideandconquer/mergesort/merge_sort_count_inversions.R
#
# Merge sort as a divide-and-conquer lesson: while merging two sorted halves
# we can count, for free, how many pairs are out of order.
#
# Naming: the plain sorting lesson already defines `merge_sort()` in
# algorithms/sorting/mergesort, and every top-level R name must be unique
# across this folder, so this file uses a more specific name.
#
# Author: Animesh Kumar Dubey

#' Sort a vector and count its inversions with merge sort.
#'
#' An inversion is a pair of positions `i < j` with `items[i] > items[j]`
#' (equal values are NOT an inversion). Divide: split in half and solve each
#' half recursively (inversions inside each half). Combine: merge the two
#' sorted halves; whenever the next value comes from the RIGHT half, it is
#' smaller than every value still waiting in the left half, so it forms an
#' inversion with each of them: add `remaining left count`, not 1. On a tie
#' take from the LEFT half (`<=`), so equal pairs are never counted.
#' O(n log n) time, O(n) extra space, recursion depth O(log n).
#'
#' @param items Numeric vector (or list of numbers). Not modified.
#' @return `list(sorted = <numeric>, inversions = <double>)`.
#' @examples
#' merge_sort_count_inversions(c(2, 4, 1, 3, 5))$inversions  # 3
merge_sort_count_inversions <- function(items) {
  xs <- as_numeric_vector(items, "items")
  sort_count <- function(a) {
    n <- length(a)
    if (n <= 1L) return(list(sorted = a, inversions = 0))
    mid <- n %/% 2L
    left <- sort_count(a[seq_len(mid)])
    right <- sort_count(a[(mid + 1L):n])
    l <- left$sorted
    r <- right$sorted
    merged <- numeric(n)
    inversions <- left$inversions + right$inversions
    i <- 1L; j <- 1L; k <- 1L
    while (i <= length(l) && j <= length(r)) {
      if (l[i] <= r[j]) {                     # tie: left first, not an inversion
        merged[k] <- l[i]; i <- i + 1L
      } else {
        merged[k] <- r[j]; j <- j + 1L
        inversions <- inversions + (length(l) - i + 1L)   # every waiting left value
      }
      k <- k + 1L
    }
    # One half is used up; copy what is left of the other (already sorted).
    if (i <= length(l)) merged[k:n] <- l[i:length(l)]
    if (j <= length(r)) merged[k:n] <- r[j:length(r)]
    list(sorted = merged, inversions = inversions)
  }
  sort_count(xs)
}

# ---- Demo -------------------------------------------------------------------

#' Demo: sorting while counting the out-of-order pairs.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/divideandconquer/mergesort/merge_sort_count_inversions.R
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

    cat("== Merge sort counting inversions ==\n")
    r <- merge_sort_count_inversions(c(2, 4, 1, 3, 5))
    say("merge_sort_count_inversions(2, 4, 1, 3, 5) -> sorted %s, inversions %s", fmt(r$sorted), fmt(r$inversions))
    r <- merge_sort_count_inversions(5:1)
    say("reversed 5..1 -> sorted %s, inversions %s (n(n-1)/2)", fmt(r$sorted), fmt(r$inversions))
    show("inversions of c(2, 2, 2)", merge_sort_count_inversions(c(2, 2, 2))$inversions)  # edge case: ties are not inversions
    show("merge_sort_count_inversions(c(1, NA))", merge_sort_count_inversions(c(1, NA)))  # error path
  })
}
