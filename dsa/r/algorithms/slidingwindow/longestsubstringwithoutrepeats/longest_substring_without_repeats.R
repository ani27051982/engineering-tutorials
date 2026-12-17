# algorithms/slidingwindow/longestsubstringwithoutrepeats/longest_substring_without_repeats.R
#
# Variable-size sliding window with a "last seen at" table.
#
# Author: Animesh Kumar Dubey

#' Longest substring whose characters are all distinct (leftmost on ties).
#'
#' The window `start..i` never holds a repeated character. For each new
#' character `ch` at position `i`: if `ch` was last seen INSIDE the window
#' (`last[ch] >= start`), move `start` just past that position; a last
#' sighting before `start` is ignored, otherwise `start` would jump
#' BACKWARDS (`"abba"` would then give 3 instead of 2). Record the window
#' only when it is strictly longer than the best so far, which keeps the
#' leftmost answer on ties (`"pwwkew"` gives `"wke"`, not `"kew"`).
#' Characters are compared by code, so the check is case-sensitive.
#' O(n) time, O(alphabet) space for the table.
#'
#' @param s A single string (ASCII).
#' @return The substring (its length is `nchar()` of it); `""` for `""`.
#' @examples
#' longest_substring_without_repeats("abcabcbb")  # "abc"
longest_substring_without_repeats <- function(s) {
  if (!is.character(s) || length(s) != 1L || is.na(s)) raise_value_error("s must be a single string")
  codes <- utf8ToInt(s)
  if (length(codes) == 0L) return("")
  last <- rep(0L, max(codes))     # last[code] = 1-based position last seen; 0 = never
  start <- 1L
  best_start <- 1L
  best_len <- 0L
  for (i in seq_along(codes)) {
    ch <- codes[i]
    if (last[ch] >= start) start <- last[ch] + 1L   # 0 is never >= start
    last[ch] <- i
    if (i - start + 1L > best_len) {                 # strictly longer only
      best_start <- start
      best_len <- i - start + 1L
    }
  }
  substr(s, best_start, best_start + best_len - 1L)
}

# ---- Demo -------------------------------------------------------------------

#' Demo: a window that jumps its left edge past the last repeat.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/slidingwindow/longestsubstringwithoutrepeats/longest_substring_without_repeats.R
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

    cat("== Longest substring without repeats ==\n")
    for (s in c("abcabcbb", "bbbbb", "pwwkew", "abba")) {
      show(sprintf("longest_substring_without_repeats(\"%s\")", s), longest_substring_without_repeats(s))
    }
    show("longest_substring_without_repeats(\"\")", longest_substring_without_repeats(""))  # edge case
    show("longest_substring_without_repeats(42)", longest_substring_without_repeats(42))  # error path
  })
}
