# algorithms/slidingwindow/minimumwindowsubstring/minimum_window_substring.R
#
# Variable-size sliding window: grow on the right until the window is valid,
# then shrink on the left while it stays valid.
#
# Author: Animesh Kumar Dubey

#' Shortest substring of `s` that contains every character of `t`.
#'
#' Multiplicity counts: for `t = "aa"` the window needs two "a". Matching
#' is case-sensitive. Bookkeeping:
#' * `need[ch]` = how many more `ch` the window needs (negative = surplus);
#' * `missing` = total characters of `t` still missing (window valid at 0).
#' Steps: move `right` over `s`; a character that was still needed lowers
#' `missing`. While `missing == 0`, record the window if it is STRICTLY
#' shorter than the best (keeps the leftmost on ties), then drop `s[left]`:
#' if that makes its count positive, the window is missing it again.
#' Each position enters and leaves the window once.
#' O(|s| + |t|) time, O(alphabet) space.
#'
#' @param s,t Single strings (ASCII).
#' @return The shortest window, leftmost on ties; `""` if there is none or
#'   if `t` is empty.
#' @examples
#' minimum_window_substring("ADOBECODEBANC", "ABC")  # "BANC"
minimum_window_substring <- function(s, t) {
  if (!is.character(s) || length(s) != 1L || is.na(s) ||
      !is.character(t) || length(t) != 1L || is.na(t)) {
    raise_value_error("s and t must be single strings")
  }
  sc <- utf8ToInt(s)
  tc <- utf8ToInt(t)
  if (length(tc) == 0L || length(sc) == 0L) return("")
  need <- integer(max(c(sc, tc)))
  for (ch in tc) need[ch] <- need[ch] + 1L
  missing <- length(tc)
  left <- 1L
  best_start <- 0L
  best_len <- .Machine$integer.max
  for (right in seq_along(sc)) {
    ch <- sc[right]
    if (need[ch] > 0L) missing <- missing - 1L
    need[ch] <- need[ch] - 1L
    while (missing == 0L) {
      if (right - left + 1L < best_len) {
        best_start <- left
        best_len <- right - left + 1L
      }
      out_ch <- sc[left]
      need[out_ch] <- need[out_ch] + 1L
      if (need[out_ch] > 0L) missing <- missing + 1L
      left <- left + 1L
    }
  }
  if (best_start == 0L) "" else substr(s, best_start, best_start + best_len - 1L)
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the shortest window of s that contains every character of t.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/slidingwindow/minimumwindowsubstring/minimum_window_substring.R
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

    cat("== Minimum window substring ==\n")
    show("minimum_window_substring(\"ADOBECODEBANC\", \"ABC\")", minimum_window_substring("ADOBECODEBANC", "ABC"))
    show("minimum_window_substring(\"aa\", \"aa\")", minimum_window_substring("aa", "aa"))  # counts matter
    show("minimum_window_substring(\"a\", \"aa\")", minimum_window_substring("a", "aa"))    # edge case: none
    show("minimum_window_substring(\"abc\", 1)", minimum_window_substring("abc", 1))        # error path
  })
}
