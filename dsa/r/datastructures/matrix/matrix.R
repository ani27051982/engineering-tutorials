# datastructures/matrix/matrix.R
#
# Matrix operations written out by hand: add, multiply, transpose, rotate
# 90 degrees clockwise, spiral order, and search in a matrix whose rows and
# columns are sorted.
#
# R already has a matrix type with `+`, `%*%` and `t()` built in (and the
# unit tests use them to check these functions). The point of the lesson is
# the index arithmetic behind them, which is the same in every language.
#
# Inputs: a base R numeric matrix, or a list of rows such as
# list(c(1, 2), c(3, 4)) (the JSON shape [[1, 2], [3, 4]]). A VALID matrix
# is 0 x 0 (`list()` or `matrix(numeric(0), 0, 0)`), or has at least one row
# and one column, all rows of equal length. A row of length zero (`[[]]`)
# and ragged rows are errors, raised when the input is read.
# Outputs: base R matrices (0 x 0 for an empty result); `matrix_to_rows()`
# turns one back into a list of rows.
#
# Positions in the comments are 0-based like everywhere in this folder;
# the code adds 1 when it indexes the R matrix.
#
# Author: Animesh Kumar Dubey

#' Read a matrix argument: a numeric matrix or a list of equal-length rows.
#'
#' @param a A numeric matrix, or a list of numeric rows.
#' @param name Argument name for error messages.
#' @return A numeric matrix (0 x 0 for an empty input); `tutorial_value_error`
#'   for `[[]]`, ragged rows, or non-numbers.
matrix_from_rows <- function(a, name = "a") {
  if (is.matrix(a)) {
    if (!is.numeric(a) || anyNA(a)) raise_value_error(sprintf("%s must be a numeric matrix without NA", name))
    if (xor(nrow(a) == 0L, ncol(a) == 0L)) raise_value_error(sprintf("%s has rows of length zero", name))
    storage.mode(a) <- "double"
    return(unname(a))
  }
  if (!is.list(a)) raise_value_error(sprintf("%s must be a matrix or a list of rows", name))
  if (length(a) == 0L) return(matrix(numeric(0), 0L, 0L))
  rows <- lapply(a, as_numeric_vector, what = sprintf("every row of %s", name))
  widths <- lengths(rows)
  if (widths[1L] == 0L) raise_value_error(sprintf("%s has rows of length zero", name))
  if (any(widths != widths[1L])) raise_value_error(sprintf("%s has rows of different lengths (ragged)", name))
  matrix(unlist(rows), nrow = length(rows), byrow = TRUE)
}

#' Turn a matrix into a list of rows (the JSON shape `[[...], ...]`).
#'
#' @param m A matrix.
#' @return A list with one numeric vector per row; `list()` for 0 rows.
matrix_to_rows <- function(m) lapply(seq_len(nrow(m)), function(i) as.numeric(m[i, ]))

#' Element-wise sum of two matrices of the same shape.
#'
#' Complexity: O(m * n).
#'
#' @param a,b Matrices (or lists of rows) of the same shape.
#' @return The m x n sum; `tutorial_value_error` when the shapes differ.
#' @examples
#' matrix_add(list(c(1, 2), c(3, 4)), list(c(10, 20), c(30, 40)))   # rows 11 22 / 33 44
matrix_add <- function(a, b) {
  a <- matrix_from_rows(a, "a")
  b <- matrix_from_rows(b, "b")
  if (!identical(dim(a), dim(b))) {
    raise_value_error(sprintf("cannot add a %dx%d and a %dx%d matrix", nrow(a), ncol(a), nrow(b), ncol(b)))
  }
  out <- matrix(0, nrow(a), ncol(a))
  for (i in seq_len(nrow(a))) {
    for (j in seq_len(ncol(a))) out[i, j] <- a[i, j] + b[i, j]
  }
  out
}

#' Matrix product (m x k) times (k x n) = (m x n).
#'
#' Entry [i, j] is the dot product of row i of `a` with column j of `b`:
#' sum over t of a[i, t] * b[t, j]. That only makes sense when `a` has as
#' many columns as `b` has rows (the INNER dimensions); the outer ones give
#' the result's shape. Strassen's faster method lives in
#' algorithms/divideandconquer.
#'
#' Complexity: O(m * k * n) (O(n^3) for square matrices).
#'
#' @param a An m x k matrix (or list of rows).
#' @param b A k x n matrix (or list of rows).
#' @return The m x n product (`[] . []` gives 0 x 0); `tutorial_value_error`
#'   when `ncol(a) != nrow(b)`.
#' @examples
#' matrix_multiply(list(c(1, 2, 3)), list(4, 5, 6))   # 1 x 1 matrix: 32
matrix_multiply <- function(a, b) {
  a <- matrix_from_rows(a, "a")
  b <- matrix_from_rows(b, "b")
  if (ncol(a) != nrow(b)) {
    raise_value_error(sprintf("cannot multiply %dx%d by %dx%d: inner dimensions differ",
                              nrow(a), ncol(a), nrow(b), ncol(b)))
  }
  out <- matrix(0, nrow(a), ncol(b))
  for (i in seq_len(nrow(a))) {
    for (j in seq_len(ncol(b))) {
      total <- 0
      for (t in seq_len(ncol(a))) total <- total + a[i, t] * b[t, j]
      out[i, j] <- total
    }
  }
  out
}

#' Transpose: rows become columns, `out[j, i] = a[i, j]`.
#'
#' Complexity: O(m * n).
#'
#' @param a An m x n matrix (or list of rows).
#' @return The n x m transpose.
#' @examples
#' matrix_transpose(list(c(1, 2, 3), c(4, 5, 6)))   # rows 1 4 / 2 5 / 3 6
matrix_transpose <- function(a) {
  a <- matrix_from_rows(a, "a")
  out <- matrix(0, ncol(a), nrow(a))
  for (i in seq_len(nrow(a))) {
    for (j in seq_len(ncol(a))) out[j, i] <- a[i, j]
  }
  out
}

#' A NEW matrix rotated 90 degrees clockwise.
#'
#' An m x n input becomes n x m: with 0-based positions,
#' `out[j][m - 1 - i] = a[i][j]`, so the first row becomes the last column
#' and the first column (read bottom-up) becomes the first row. (Equivalent
#' to transposing and then reversing every row.) The input is not changed.
#'
#' Complexity: O(m * n).
#'
#' @param a An m x n matrix (or list of rows).
#' @return The n x m rotated matrix.
#' @examples
#' matrix_rotate_clockwise(list(c(1, 2, 3), c(4, 5, 6)))   # rows 4 1 / 5 2 / 6 3
matrix_rotate_clockwise <- function(a) {
  a <- matrix_from_rows(a, "a")
  m <- nrow(a)
  out <- matrix(0, ncol(a), m)
  for (i in seq_len(m)) {
    for (j in seq_len(ncol(a))) {
      # 0-based out[j - 1][m - 1 - (i - 1)] = a[i - 1][j - 1], shifted to 1-based:
      out[j, m - i + 1L] <- a[i, j]
    }
  }
  out
}

#' The elements in spiral order: top row left to right, right column down,
#' bottom row right to left, left column up, then the same one ring inward.
#'
#' Four boundaries (top, bottom, left, right) shrink after each side is
#' walked. When only a single row or a single column is left, it must be
#' walked ONCE: the bottom-row and left-column steps are skipped when the
#' boundaries have met, otherwise those elements are emitted twice.
#'
#' Complexity: O(m * n).
#'
#' @param a An m x n matrix (or list of rows).
#' @return A numeric vector of length m * n.
#' @examples
#' matrix_spiral_order(list(c(1, 2, 3), c(4, 5, 6), c(7, 8, 9)))   # 1 2 3 6 9 8 7 4 5
matrix_spiral_order <- function(a) {
  a <- matrix_from_rows(a, "a")
  out <- numeric(nrow(a) * ncol(a))
  k <- 0L
  emit <- function(x) {              # append to the pre-sized result (in place)
    k <<- k + 1L
    out[k] <<- x
  }
  top <- 1L; bottom <- nrow(a); left <- 1L; right <- ncol(a)
  while (top <= bottom && left <= right) {
    for (j in left:right) emit(a[top, j])                          # top row
    top <- top + 1L
    if (top <= bottom) for (i in top:bottom) emit(a[i, right])     # right column
    right <- right - 1L
    if (top <= bottom && left <= right) {                          # bottom row, if one is left
      for (j in right:left) emit(a[bottom, j])
      bottom <- bottom - 1L
    }
    if (left <= right && top <= bottom) {                          # left column, if one is left
      for (i in bottom:top) emit(a[i, left])
      left <- left + 1L
    }
  }
  out
}

#' Find `target` in a matrix whose rows and columns are both ascending.
#'
#' Staircase walk from the TOP-RIGHT corner: there, everything to the left
#' is smaller and everything below is larger. Equal: found. Current value
#' larger than the target: the whole column below is larger too, so step
#' left. Smaller: the whole row to the left is smaller too, so step down.
#' Each step discards a row or a column. With duplicates, the first
#' position this walk meets is returned.
#'
#' Complexity: O(m + n).
#'
#' @param a An m x n matrix (or list of rows), rows and columns ascending.
#' @param target A single number.
#' @return `c(row, col)` (0-based), or `c(-1, -1)` when absent.
#' @examples
#' grid <- list(c(1, 4, 7), c(2, 5, 8), c(3, 6, 9))
#' matrix_search_sorted(grid, 5)    # 1 1
#' matrix_search_sorted(grid, 10)   # -1 -1
matrix_search_sorted <- function(a, target) {
  a <- matrix_from_rows(a, "a")
  if (!is.numeric(target) || length(target) != 1L || is.na(target)) raise_value_error("target must be a single number")
  i <- 1L
  j <- ncol(a)
  while (i <= nrow(a) && j >= 1L) {
    current <- a[i, j]
    if (current == target) return(c(i - 1, j - 1))
    if (current > target) j <- j - 1L else i <- i + 1L
  }
  c(-1, -1)
}

# ---- Demo -------------------------------------------------------------------

#' Demo: add, multiply, transpose, rotate, spiral order and search in a sorted matrix.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/matrix/matrix.R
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

    cat("== Matrix ==\n")
    rows <- function(m) fmt(matrix_to_rows(m))
    a <- list(c(1, 2, 3), c(4, 5, 6))
    say("a -> %s", rows(matrix_from_rows(a)))
    say("matrix_add(a, a) -> %s", rows(matrix_add(a, a)))
    say("matrix_transpose(a) -> %s", rows(matrix_transpose(a)))
    # (2 x 3) times (3 x 2) gives 2 x 2.
    say("matrix_multiply(a, t(a)) -> %s", rows(matrix_multiply(a, matrix_transpose(a))))
    say("matrix_rotate_clockwise(a) -> %s", rows(matrix_rotate_clockwise(a)))
    show("matrix_spiral_order(3 x 4)", matrix_spiral_order(list(1:4, 5:8, 9:12)))
    # Rows and columns are both sorted, so the search starts at the top-right corner.
    show("matrix_search_sorted([[1, 4], [2, 5]], 5)", matrix_search_sorted(list(c(1, 4), c(2, 5)), 5))
    show("matrix_search_sorted([[1, 4], [2, 5]], 3)", matrix_search_sorted(list(c(1, 4), c(2, 5)), 3))
    show("matrix_multiply(a, a)", matrix_multiply(a, a))  # error path: 3 columns vs 2 rows
  })
}
