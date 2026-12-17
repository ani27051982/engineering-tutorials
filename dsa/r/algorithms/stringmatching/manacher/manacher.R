# algorithms/stringmatching/manacher/manacher.R
#
# Manacher's algorithm: the longest palindromic substring in linear time.
#
# Author: Animesh Kumar Dubey

#' Longest palindromic substring (leftmost on ties), by Manacher's algorithm.
#'
#' Steps:
#' 1. Interleave a separator: `"aba"` becomes `# a # b # a #`. Now every
#'    palindrome, odd or even length, has a single centre (a letter or a
#'    separator), so one loop handles both (looking only at letter centres
#'    misses `"bb"` in `"cbbd"`). Here the separator is the code 0, not a
#'    real character: separators only ever face separators, so it could not
#'    clash anyway, but a non-character makes that obvious.
#' 2. `p[i]` = radius of the palindrome centred at `t[i]`. Keep the
#'    palindrome reaching furthest right, `(center, right)`; inside it, the
#'    mirror `2 * center - i` gives a free lower bound
#'    `min(right - i, p[mirror])`; then expand by comparison.
#' 3. The radius equals the palindrome's length in `s`, and (0-based) it
#'    starts at `(i - p[i]) %/% 2`. Keep the largest radius; on equal length
#'    keep the smaller start (leftmost: `"babad"` gives `"bab"`).
#' O(n) time (`right` only moves forward), O(n) space.
#'
#' @param s A single string (ASCII).
#' @return The palindrome; `""` for `""`.
#' @examples
#' manacher("forgeeksskeegfor")  # "geeksskeeg"
manacher <- function(s) {
  if (!is.character(s) || length(s) != 1L || is.na(s)) raise_value_error("s must be a single string")
  codes <- utf8ToInt(s)
  n <- length(codes)
  if (n == 0L) return("")
  size <- 2L * n + 1L
  t <- integer(size)                 # 0 everywhere = separators ...
  t[2L * seq_len(n)] <- codes        # ... letters at even R positions
  p <- integer(size)
  center <- 0L
  right <- 0L                        # 0-based like i below
  for (i in 0:(size - 1L)) {
    r <- 0L
    if (i < right) r <- min(right - i, p[2L * center - i + 1L])
    while (i - r - 1L >= 0L && i + r + 1L < size && t[i - r] == t[i + r + 2L]) r <- r + 1L
    p[i + 1L] <- r                   # t[i - r - 1] (0-based) is t[i - r] in R
    if (i + r > right) {
      center <- i
      right <- i + r
    }
  }
  best_len <- 0L
  best_start <- 0L
  for (i in 0:(size - 1L)) {
    radius <- p[i + 1L]
    start <- (i - radius) %/% 2L     # 0-based start in s
    if (radius > best_len || (radius == best_len && start < best_start)) {
      best_len <- radius
      best_start <- start
    }
  }
  substr(s, best_start + 1L, best_start + best_len)
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the longest palindromic substring in linear time.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/stringmatching/manacher/manacher.R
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

    cat("== Manacher ==\n")
    show("manacher(\"forgeeksskeegfor\")", manacher("forgeeksskeegfor"))
    show("manacher(\"babad\")", manacher("babad"))  # leftmost of "bab" and "aba"
    show("manacher(\"cbbd\")", manacher("cbbd"))    # an even-length palindrome
    show("manacher(\"\")", manacher(""))            # edge case
    show("manacher(NA)", manacher(NA))              # error path
  })
}
