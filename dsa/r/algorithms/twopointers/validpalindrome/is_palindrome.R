# algorithms/twopointers/validpalindrome/is_palindrome.R
#
# Two-pointer technique: two indices walk through the data (often from both
# ends towards each other) so that each step discards candidates that can
# never be the answer, turning an O(n^2) "try every pair" search into O(n).
#
# Author: Animesh Kumar Dubey

#' Whether `text` reads the same backwards, ignoring case and punctuation.
#'
#' Only ASCII letters and digits count. Pointers move inwards from both ends,
#' skipping other characters. O(n) time, O(n) for splitting into characters.
#'
#' @param text A single string.
#' @return TRUE or FALSE (the empty string is a palindrome).
#' @examples
#' is_palindrome("A man, a plan, a canal: Panama")  # TRUE
is_palindrome <- function(text) {
  if (!is.character(text) || length(text) != 1L) raise_value_error("text must be a single string")
  chars <- strsplit(tolower(text), "")[[1]]
  # `useBytes = TRUE` with an explicit ASCII class: non-ASCII letters such
  # as "é" are ignored, matching the other languages.
  keep <- grepl("^[a-z0-9]$", chars, useBytes = TRUE)
  i <- 1L
  j <- length(chars)
  while (i < j) {
    if (!keep[i]) { i <- i + 1L; next }
    if (!keep[j]) { j <- j - 1L; next }
    if (chars[i] != chars[j]) return(FALSE)
    i <- i + 1L
    j <- j - 1L
  }
  TRUE
}

# ---- Demo -------------------------------------------------------------------

#' Demo: comparing letters and digits from both ends, ignoring case and punctuation.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/twopointers/validpalindrome/is_palindrome.R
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

    cat("== Valid palindrome ==\n")
    show("is_palindrome(\"No 'x' in Nixon\")", is_palindrome("No 'x' in Nixon"))
    show("is_palindrome(\"race a car\")", is_palindrome("race a car"))
    show("is_palindrome(\"A man, a plan, a canal: Panama\")", is_palindrome("A man, a plan, a canal: Panama"))
    show("is_palindrome(\".,!\")", is_palindrome(".,!"))  # edge case: nothing to compare
    show("is_palindrome(121)", is_palindrome(121))       # error path
  })
}
