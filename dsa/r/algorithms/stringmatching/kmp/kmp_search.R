# algorithms/stringmatching/kmp/kmp_search.R
#
# Knuth-Morris-Pratt: after a mismatch, the prefix function tells how much of
# the pattern is still matched, so the text pointer never moves backwards.
#
# Author: Animesh Kumar Dubey

#' KMP prefix (failure) function of a string.
#'
#' `pi[i]` (0-based `i`) = length of the longest PROPER prefix of
#' `pattern[0..i]` that is also a suffix of it; `pi[0] = 0` (some books
#' use -1, which must not leak into this output). Built incrementally: `k`
#' is the current border length; on a mismatch fall back to `pi[k - 1]`
#' (the next shorter border) until the next character extends it or `k = 0`.
#' O(m) time (k rises by at most 1 per step, so it can fall at most m
#' times in total), O(m) space.
#'
#' @param pattern A single string.
#' @return Numeric vector of length `nchar(pattern)`; `numeric(0)` for `""`.
#' @examples
#' prefix_function("ababaca")  # 0 0 1 2 3 0 1
prefix_function <- function(pattern) {
  if (!is.character(pattern) || length(pattern) != 1L || is.na(pattern)) {
    raise_value_error("pattern must be a single string")
  }
  p <- utf8ToInt(pattern)
  m <- length(p)
  pi <- numeric(m)
  k <- 0
  for (i in seq_len(m)[-1L]) {          # R position i = 0-based i - 1
    while (k > 0 && p[i] != p[k + 1]) k <- pi[k]
    if (p[i] == p[k + 1]) k <- k + 1
    pi[i] <- k
  }
  pi
}

#' All start positions of `pattern` in `text`, by Knuth-Morris-Pratt.
#'
#' Scan the text once with `k` = number of pattern characters matched so
#' far. On a mismatch, fall back `k = pi[k - 1]` instead of restarting; on a
#' full match report `i - m + 1` and fall back `k = pi[m - 1]`, NOT to 0,
#' so overlapping matches (`"aa"` in `"aaaaa"`) are still found.
#' O(n + m) time, O(m) space. Same contract as [naive_search()].
#'
#' @param text,pattern Single strings (ASCII); `pattern` must not be empty.
#' @return Numeric vector of 0-based start positions, ascending.
#'   `tutorial_value_error` for an empty pattern.
#' @examples
#' kmp_search("abracadabra", "abra")  # 0 7
kmp_search <- function(text, pattern) {
  if (!is.character(text) || length(text) != 1L || is.na(text) ||
      !is.character(pattern) || length(pattern) != 1L || is.na(pattern)) {
    raise_value_error("text and pattern must be single strings")
  }
  if (!nzchar(pattern)) raise_value_error("pattern must not be empty")
  tx <- utf8ToInt(text)
  p <- utf8ToInt(pattern)
  m <- length(p)
  pi <- prefix_function(pattern)
  found <- numeric(0)
  k <- 0
  for (i in seq_along(tx)) {
    while (k > 0 && tx[i] != p[k + 1]) k <- pi[k]
    if (tx[i] == p[k + 1]) k <- k + 1
    if (k == m) {
      found <- c(found, i - m)           # R position i is 0-based i - 1; start = (i - 1) - m + 1
      k <- pi[m]                          # keep the border: overlaps are found
    }
  }
  found
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the prefix function and every (overlapping) match of a pattern.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/stringmatching/kmp/kmp_search.R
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

    cat("== Knuth-Morris-Pratt ==\n")
    show("prefix_function(\"ababaca\")", prefix_function("ababaca"))
    show("kmp_search(\"aabaabaaab\", \"aabaa\")", kmp_search("aabaabaaab", "aabaa"))  # overlapping
    show("kmp_search(\"abracadabra\", \"abra\")", kmp_search("abracadabra", "abra"))
    show("kmp_search(\"ab\", \"abc\")", kmp_search("ab", "abc"))  # edge case: pattern longer than text
    show("kmp_search(\"abc\", \"\")", kmp_search("abc", ""))      # error path
  })
}
