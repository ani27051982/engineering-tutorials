# algorithms/dynamicprogramming/longestcommonsubsequence/lcs.R
#
# Longest common subsequence length, bottom-up dynamic programming on a
# 2-D table.
#
# Author: Animesh Kumar Dubey

#' Length of the longest common subsequence of two strings.
#'
#' dp[i, j] = LCS of the first i chars of `a` and the first j chars of `b`:
#' equal last chars extend the diagonal, otherwise take the better of
#' dropping one char from either string. O(|a| * |b|) time and space.
#'
#' @param a,b Character strings.
#' @return The LCS length.
#' @examples
#' lcs("abcde", "ace")  # 3
lcs <- function(a, b) {
  if (!is.character(a) || !is.character(b) || length(a) != 1L || length(b) != 1L) {
    raise_value_error("lcs needs two single strings")
  }
  xs <- strsplit(a, "")[[1]]
  ys <- strsplit(b, "")[[1]]
  # Row/column 1 is the empty prefix, so dp[i + 1, j + 1] answers (i, j).
  dp <- matrix(0, nrow = length(xs) + 1, ncol = length(ys) + 1)
  for (i in seq_along(xs)) {
    for (j in seq_along(ys)) {
      dp[i + 1, j + 1] <- if (xs[i] == ys[j]) dp[i, j] + 1 else max(dp[i, j + 1], dp[i + 1, j])
    }
  }
  dp[length(xs) + 1, length(ys) + 1]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the LCS length of two strings.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/dynamicprogramming/longestcommonsubsequence/lcs.R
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

    cat("== Longest common subsequence ==\n")
    show("lcs(\"abcde\", \"ace\")", lcs("abcde", "ace"))
    show("lcs(\"AGGTAB\", \"GXTXAYB\")", lcs("AGGTAB", "GXTXAYB"))
    show("lcs(\"abc\", \"def\")", lcs("abc", "def"))  # nothing in common
    show("lcs(\"\", \"abc\")", lcs("", "abc"))        # edge case
    show("lcs(c(\"a\", \"b\"), \"a\")", lcs(c("a", "b"), "a"))  # error path
  })
}
