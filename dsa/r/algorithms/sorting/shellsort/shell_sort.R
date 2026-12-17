# algorithms/sorting/shellsort/shell_sort.R
#
# Shell sort: insertion sort over elements `gap` apart, for a shrinking
# sequence of gaps that ends with 1.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Shell sort with Shell's original gaps n %/% 2, n %/% 4, ..., 1.
#'
#' A gapped insertion sort makes every gap-th subsequence sorted ("gap-sorted").
#' Big gaps move far-away elements in few steps, so by the time the gap is 1
#' (a plain insertion sort, which is what guarantees correctness) the vector
#' is nearly sorted and the last pass is cheap. With these gaps the worst case
#' is O(n^2) (better sequences such as Ciura's reach about O(n^1.3) in
#' practice); O(1) extra space. NOT stable: elements jump over equal ones.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' shell_sort(c(23, 12, 1, 8, 34, 54, 2, 3))  # 1 2 3 8 12 23 34 54
shell_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  n <- length(a)
  gap <- n %/% 2L
  while (gap > 0L) {
    # gap = n %/% 2^k is always < n, so (gap + 1):n is never a backwards range.
    for (i in (gap + 1L):n) {
      x <- a[i]
      j <- i
      # Insertion sort on the chain i, i - gap, i - 2*gap, ...
      while (j > gap && x < a[j - gap]) {
        a[j] <- a[j - gap]
        j <- j - gap
      }
      a[j] <- x
    }
    gap <- gap %/% 2L
  }
  a
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Shell sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/shellsort/shell_sort.R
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

    cat("== Shell sort ==\n")
    show("shell_sort(23, 12, 1, 8, 34, 54, 2, 3)", shell_sort(c(23, 12, 1, 8, 34, 54, 2, 3)))
    show("shell_sort(c(2, 2, 1, 1)) (duplicates)", shell_sort(c(2, 2, 1, 1)))
    show("shell_sort(1:6) (already sorted)", shell_sort(1:6))
    show("shell_sort(6:1) (reversed)", shell_sort(6:1))
    show("shell_sort(numeric(0))", shell_sort(numeric(0)))  # edge case: empty in, empty out

    show("shell_sort(c(3, NA))", shell_sort(c(3, NA)))  # error path
  })
}
