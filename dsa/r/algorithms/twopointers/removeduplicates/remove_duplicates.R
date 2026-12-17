# algorithms/twopointers/removeduplicates/remove_duplicates.R
#
# Two-pointer technique: two indices walk through the data (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer, turning an O(n^2) "try every pair" search into O(n).
#
# Author: Animesh Kumar Dubey

#' Distinct values of a sorted vector, as a new vector.
#'
#' A "write" pointer marks the end of the distinct prefix; a "read" pointer
#' scans ahead and copies a value only when it differs from the last one
#' written. Duplicates are adjacent because the input is sorted. O(n).
#'
#' @param sorted Numeric vector sorted ascending.
#' @return New numeric vector without repeats (the input is unchanged).
#' @examples
#' remove_duplicates(c(1, 1, 2, 3, 3))  # 1 2 3
remove_duplicates <- function(sorted) {
  a <- as_numeric_vector(sorted, "sorted")
  if (length(a) == 0L) return(numeric(0))
  write <- 1L
  for (read in seq_along(a)[-1]) {
    if (a[read] != a[write]) {
      write <- write + 1L
      a[write] <- a[read]  # `a` is our own copy (R is copy-on-modify)
    }
  }
  as.numeric(a[seq_len(write)])
}

# ---- Demo -------------------------------------------------------------------

#' Demo: a slow write pointer and a fast read pointer over sorted input.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/twopointers/removeduplicates/remove_duplicates.R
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

    cat("== Remove duplicates ==\n")
    show("remove_duplicates(c(0, 0, 1, 1, 1, 2, 2, 3))", remove_duplicates(c(0, 0, 1, 1, 1, 2, 2, 3)))
    show("remove_duplicates(c(4, 4, 4))", remove_duplicates(c(4, 4, 4)))
    show("remove_duplicates(numeric(0))", remove_duplicates(numeric(0)))  # edge case
    show("remove_duplicates(\"a\")", remove_duplicates("a"))              # error path
  })
}
