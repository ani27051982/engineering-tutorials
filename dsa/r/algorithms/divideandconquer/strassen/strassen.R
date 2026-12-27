# algorithms/divideandconquer/strassen/strassen.R
#
# Strassen's matrix multiplication: 7 recursive half-size products instead
# of the 8 of the schoolbook block method, so T(n) = 7 T(n/2) + O(n^2).
#
# R note: matrices are built in, so the block additions and subtractions are
# plain `+` and `-` on matrices; only the multiplication is done by hand.
#
# Author: Animesh Kumar Dubey

#' Turn a matrix argument into a numeric matrix (private helper).
#'
#' Accepts a numeric matrix or a list of rows (the fixture shape).
#'
#' @param m Candidate matrix.
#' @param name Argument name for error messages.
#' @return Numeric matrix; `tutorial_value_error` for an empty matrix
#'   (`list()`, `list(list())`, zero rows or columns) or ragged rows.
#' @keywords internal
more_strassen_matrix <- function(m, name) {
  if (!is.matrix(m)) {
    if (!is.list(m) || length(m) == 0L) raise_value_error(paste(name, "must not be empty"))
    rows <- lapply(m, unlist)
    width <- length(rows[[1]])
    if (width == 0L) raise_value_error(paste(name, "must not be empty"))
    if (any(lengths(rows) != width)) raise_value_error(paste(name, "has rows of different lengths"))
    m <- matrix(unlist(rows), nrow = length(rows), byrow = TRUE)
  }
  if (nrow(m) == 0L || ncol(m) == 0L) raise_value_error(paste(name, "must not be empty"))
  if (!is.numeric(m) || anyNA(m)) raise_value_error(paste(name, "must hold numbers without NA"))
  matrix(as.numeric(m), nrow(m), ncol(m))
}

#' Multiply two square matrices of power-of-two size (private helper).
#'
#' The recursion of [strassen()]: split each operand into four `h x h`
#' blocks and combine seven products
#' \preformatted{
#' M1 = (A11 + A22)(B11 + B22)   M5 = (A11 + A12) B22
#' M2 = (A21 + A22) B11          M6 = (A21 - A11)(B11 + B12)
#' M3 = A11 (B12 - B22)          M7 = (A12 - A22)(B21 + B22)
#' M4 = A22 (B21 - B11)
#' C11 = M1 + M4 - M5 + M7       C12 = M3 + M5
#' C21 = M2 + M4                 C22 = M1 - M2 + M3 + M6
#' }
#' Recurses down to 1x1 (no cut-over to the schoolbook product, so the
#' structure stays visible; real code switches below ~64x64).
#'
#' @param x,y Square numeric matrices of the same power-of-two size.
#' @return The product `x %*% y`.
#' @keywords internal
more_strassen_square <- function(x, y) {
  n <- nrow(x)
  # Checked after every step: Strassen multiplies SUMS and lets large terms cancel, so an
  # intermediate value can be rounded although the true answer is small.
  ex <- function(m) require_exact(m, "an intermediate value of strassen")
  if (n == 1L) return(ex(x * y))
  h <- n %/% 2L
  top <- seq_len(h)
  bottom <- top + h
  a11 <- x[top, top, drop = FALSE];    a12 <- x[top, bottom, drop = FALSE]
  a21 <- x[bottom, top, drop = FALSE]; a22 <- x[bottom, bottom, drop = FALSE]
  b11 <- y[top, top, drop = FALSE];    b12 <- y[top, bottom, drop = FALSE]
  b21 <- y[bottom, top, drop = FALSE]; b22 <- y[bottom, bottom, drop = FALSE]
  m1 <- more_strassen_square(ex(a11 + a22), ex(b11 + b22))
  m2 <- more_strassen_square(ex(a21 + a22), b11)
  m3 <- more_strassen_square(a11, ex(b12 - b22))
  m4 <- more_strassen_square(a22, ex(b21 - b11))
  m5 <- more_strassen_square(ex(a11 + a12), b22)
  m6 <- more_strassen_square(ex(a21 - a11), ex(b11 + b12))
  m7 <- more_strassen_square(ex(a12 - a22), ex(b21 + b22))
  out <- matrix(0, n, n)
  out[top, top] <- ex(ex(ex(m1 + m4) - m5) + m7)
  out[top, bottom] <- ex(m3 + m5)
  out[bottom, top] <- ex(m2 + m4)
  out[bottom, bottom] <- ex(ex(ex(m1 - m2) + m3) + m6)
  out
}

#' Matrix product `a x b` with Strassen's algorithm.
#'
#' Steps:
#' 1. Validate: both non-empty and rectangular, `ncol(a) == nrow(b)`.
#' 2. Pad both with zeros to `s x s`, `s` = the smallest power of two
#'    `>= max(nrow(a), ncol(a), ncol(b))`. Zero rows and columns do not change
#'    the product of the original parts.
#' 3. Multiply the padded squares recursively (seven half-size products).
#' 4. Cut the result back to `nrow(a) x ncol(b)` (keeping the padding is a
#'    classic bug).
#' O(n^log2(7)) ~ O(n^2.81) multiplications instead of O(n^3); O(n^2) extra
#' space per level. Exact for whole numbers: a value that passes 2^53 - 1 on the
#' way is an error, not a rounded product.
#'
#' @param a,b Numeric matrices, or lists of rows.
#' @return The product as a numeric matrix with `nrow(a)` rows and `ncol(b)`
#'   columns. `tutorial_value_error` for an empty or ragged matrix, when
#'   `ncol(a) != nrow(b)`, or when an intermediate value passes 2^53 - 1.
#' @examples
#' strassen(list(c(1, 2), c(3, 4)), list(c(5, 6), c(7, 8)))  # 19 22 / 43 50
strassen <- function(a, b) {
  x <- more_strassen_matrix(a, "a")
  y <- more_strassen_matrix(b, "b")
  if (ncol(x) != nrow(y)) raise_value_error("ncol(a) must equal nrow(b)")
  s <- 1L
  while (s < max(nrow(x), ncol(x), ncol(y))) s <- 2L * s
  pad <- function(m) {
    out <- matrix(0, s, s)
    out[seq_len(nrow(m)), seq_len(ncol(m))] <- m
    out
  }
  full <- more_strassen_square(pad(x), pad(y))
  full[seq_len(nrow(x)), seq_len(ncol(y)), drop = FALSE]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: seven recursive products instead of eight, checked against %*%.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/divideandconquer/strassen/strassen.R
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

    cat("== Strassen matrix multiplication ==\n")
    rows <- function(m) fmt(lapply(seq_len(nrow(m)), function(i) m[i, ]))
    a <- rbind(c(1, 2), c(3, 4)); b <- rbind(c(5, 6), c(7, 8))
    say("strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]]) -> %s", rows(strassen(a, b)))
    # Non-square or odd sizes are padded to a power of two inside.
    p <- strassen(matrix(1:6, 2), matrix(1:6, 3))
    say("strassen(2 x 3, 3 x 2) -> %s, equals %%*%% %s", rows(p), isTRUE(all.equal(p, matrix(1:6, 2) %*% matrix(1:6, 3))))
    say("strassen(1 x 1) -> %s", rows(strassen(matrix(3), matrix(4))))  # edge case
    show("strassen(2 x 2, 3 x 2)", strassen(a, matrix(1:6, 3)))          # error path
  })
}
