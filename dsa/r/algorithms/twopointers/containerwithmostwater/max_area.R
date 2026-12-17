# algorithms/twopointers/containerwithmostwater/max_area.R
#
# Two-pointer technique: two indices walk through the data (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer, turning an O(n^2) "try every pair" search into O(n).
#
# Author: Animesh Kumar Dubey

#' Container with most water.
#'
#' Width shrinks with every step, so the only hope of a bigger area is a
#' taller short side: always move the pointer at the SHORTER line (moving
#' the taller one can never help). O(n).
#'
#' @param heights Non-negative numeric vector of line heights.
#' @return Largest area (j - i) * min(h[i], h[j]); 0 for fewer than 2 lines.
#' @examples
#' max_area(c(1, 8, 6, 2, 5, 4, 8, 3, 7))  # 49
max_area <- function(heights) {
  h <- as_numeric_vector(heights, "heights")
  i <- 1L
  j <- length(h)
  best <- 0
  while (i < j) {
    best <- max(best, (j - i) * min(h[i], h[j]))
    if (h[i] < h[j]) i <- i + 1L else j <- j - 1L
  }
  best
}

# ---- Demo -------------------------------------------------------------------

#' Demo: moving the shorter wall inwards.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/twopointers/containerwithmostwater/max_area.R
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

    cat("== Container with most water ==\n")
    show("max_area(c(1, 8, 6, 2, 5, 4, 8, 3, 7))", max_area(c(1, 8, 6, 2, 5, 4, 8, 3, 7)))
    show("max_area(c(1, 1))", max_area(c(1, 1)))
    show("max_area(c(5))", max_area(c(5)))          # edge case: one line holds nothing
    show("max_area(c(1, NA))", max_area(c(1, NA)))  # error path
  })
}
