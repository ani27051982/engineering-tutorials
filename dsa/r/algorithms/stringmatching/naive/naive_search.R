# algorithms/stringmatching/naive/naive_search.R
#
# Naive (brute-force) string search: try the pattern at every alignment.
#
# All four search lessons (naive, kmp, rabinkarp, zalgorithm) share one
# contract: every 0-based start position where `pattern` occurs in `text`,
# ascending, overlapping matches included; `numeric(0)` when the pattern is
# longer than the text; an empty pattern is an error.
#
# Author: Animesh Kumar Dubey

#' All start positions of `pattern` in `text`, by trying every alignment.
#'
#' For each start `i = 0..n-m` compare the `m` pattern characters with the
#' text window. The last alignment is `n - m` itself: stopping at `i < n - m`
#' misses a match at the very end (e.g. when the pattern is the whole text).
#' Characters are compared by code, so the search is case-sensitive.
#' O(n * m) time in the worst case (`"aaaa...a"` / `"aa...ab"`), O(1) extra
#' space besides the codes.
#'
#' @param text,pattern Single strings (ASCII); `pattern` must not be empty.
#' @return Numeric vector of 0-based start positions, ascending.
#'   `tutorial_value_error` for an empty pattern.
#' @examples
#' naive_search("aaaaa", "aa")  # 0 1 2 3
naive_search <- function(text, pattern) {
  if (!is.character(text) || length(text) != 1L || is.na(text) ||
      !is.character(pattern) || length(pattern) != 1L || is.na(pattern)) {
    raise_value_error("text and pattern must be single strings")
  }
  if (!nzchar(pattern)) raise_value_error("pattern must not be empty")
  tx <- utf8ToInt(text)
  pt <- utf8ToInt(pattern)
  n <- length(tx)
  m <- length(pt)
  found <- numeric(0)
  if (m > n) return(found)
  for (i in 0:(n - m)) {                 # 0-based start; includes n - m
    j <- 1L
    while (j <= m && tx[i + j] == pt[j]) j <- j + 1L
    if (j > m) found <- c(found, i)
  }
  found
}

# ---- Demo -------------------------------------------------------------------

#' Demo: trying the pattern at every start position.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/stringmatching/naive/naive_search.R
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

    cat("== Naive string search ==\n")
    show("naive_search(\"abracadabra\", \"abra\")", naive_search("abracadabra", "abra"))
    show("naive_search(\"aaaaa\", \"aa\")", naive_search("aaaaa", "aa"))  # overlapping
    show("naive_search(\"abc\", \"d\")", naive_search("abc", "d"))
    show("naive_search(\"ab\", \"abc\")", naive_search("ab", "abc"))  # edge case
    show("naive_search(\"abc\", \"\")", naive_search("abc", ""))      # error path
  })
}
