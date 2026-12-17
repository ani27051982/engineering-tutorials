# algorithms/stringmatching/rabinkarp/rabin_karp.R
#
# Rabin-Karp: compare a rolling hash of each text window with the pattern's
# hash, and only compare characters when the hashes agree.
#
# The hash is fixed so that all six languages agree:
#   h("") = 0,  h = (h * 256 + code(ch)) mod 1,000,000,007   (Horner form)
# R note: every intermediate value stays below 2^53 (at most
# p * 256 + 255, and 127 * p in the rolling step), so doubles are exact and
# no 64-bit integers are needed.
#
# Author: Animesh Kumar Dubey

#' Rabin-Karp polynomial hash of a string.
#'
#' Horner's rule: `h = (h * 256 + code(ch)) mod 1e9+7` for each character.
#' O(n) time, O(1) extra space.
#'
#' @param s A single string (ASCII).
#' @return The hash, a whole number in `[0, 1e9+7)` (0 for `""`).
#' @examples
#' rabin_karp_hash("ab")  # 24930 = 97 * 256 + 98
rabin_karp_hash <- function(s) {
  if (!is.character(s) || length(s) != 1L || is.na(s)) raise_value_error("s must be a single string")
  p <- 1000000007
  h <- 0
  for (code in utf8ToInt(s)) h <- (h * 256 + code) %% p
  h
}

#' All start positions of `pattern` in `text`, by Rabin-Karp.
#'
#' Steps:
#' 1. Hash the pattern and the first window of the text.
#' 2. For each window: if the hashes agree, VERIFY character by character
#'    (different strings can share a hash: "cavsow" and "wxuuev" do), then
#'    roll the hash to the next window in O(1):
#'    `h = ((h - code(out) * high) mod p * 256 + code(in)) mod p`,
#'    with `high = 256^(m-1) mod p`, the weight of the leaving character.
#'    R's `%%` already returns a value in `[0, p)` for a negative left side;
#'    in Java, Go, JS or Rust `%` can be negative and must be fixed by `+ p`.
#' O(n + m) expected time, O(n * m) worst case (every window a hash hit),
#' O(1) extra space. Same contract as [naive_search()].
#'
#' @param text,pattern Single strings (ASCII); `pattern` must not be empty.
#' @return Numeric vector of 0-based start positions, ascending.
#'   `tutorial_value_error` for an empty pattern.
#' @examples
#' rabin_karp_search("cavsowwxuuevcavsow", "wxuuev")  # 6 (the two "cavsow" are false hits)
rabin_karp_search <- function(text, pattern) {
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
  p <- 1000000007
  high <- 1
  for (step in seq_len(m - 1L)) high <- (high * 256) %% p
  target <- rabin_karp_hash(pattern)
  h <- 0
  for (code in tx[seq_len(m)]) h <- (h * 256 + code) %% p
  for (i in 0:(n - m)) {                       # 0-based window start
    if (h == target && all(tx[i + seq_len(m)] == pt)) found <- c(found, i)
    if (i + m < n) {
      h <- ((h - tx[i + 1L] * high) %% p * 256 + tx[i + m + 1L]) %% p
    }
  }
  found
}

# ---- Demo -------------------------------------------------------------------

#' Demo: a rolling hash, with every hash hit confirmed character by character.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/stringmatching/rabinkarp/rabin_karp.R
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

    cat("== Rabin-Karp ==\n")
    show("rabin_karp_hash(\"ab\")", rabin_karp_hash("ab"))  # 97 * 256 + 98
    show("rabin_karp_search(\"abracadabra\", \"abra\")", rabin_karp_search("abracadabra", "abra"))
    show("rabin_karp_search(\"cavsowwxuuevcavsow\", \"wxuuev\")", rabin_karp_search("cavsowwxuuevcavsow", "wxuuev"))
    show("rabin_karp_search(\"ab\", \"abc\")", rabin_karp_search("ab", "abc"))  # edge case
    show("rabin_karp_search(\"abc\", \"\")", rabin_karp_search("abc", ""))      # error path
  })
}
