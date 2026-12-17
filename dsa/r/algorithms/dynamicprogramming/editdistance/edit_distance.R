# algorithms/dynamicprogramming/editdistance/edit_distance.R
#
# Levenshtein edit distance with two rolling rows of the DP table.
#
# Author: Animesh Kumar Dubey

#' Levenshtein distance between two strings.
#'
#' The fewest single-character edits (insert, delete, substitute; each costs
#' 1, no transpositions) that turn `a` into `b`. Case-sensitive: characters
#' are compared by their code, so "A" and "a" differ.
#'
#' Table: `d[i, j]` = distance between the first `i` characters of `a` and
#' the first `j` of `b`. Row 0 is `0..|b|` (insert everything) and column 0 is
#' `0..|a|` (delete everything); then
#' `d[i, j] = min(d[i-1, j] + 1, d[i, j-1] + 1, d[i-1, j-1] + (a_i != b_j))`.
#' Row `i` only reads row `i - 1`, so two vectors are enough.
#' O(|a| * |b|) time, O(|b|) extra space.
#'
#' @param a,b Single character strings.
#' @return The distance, as a double.
#' @examples
#' edit_distance("kitten", "sitting")  # 3
edit_distance <- function(a, b) {
  if (!is.character(a) || length(a) != 1L || is.na(a) ||
      !is.character(b) || length(b) != 1L || is.na(b)) {
    raise_value_error("edit_distance needs two single strings")
  }
  xs <- utf8ToInt(a)
  ys <- utf8ToInt(b)
  # prev[j + 1] holds d[i - 1, j]; R vectors start at 1, so column j lives at j + 1.
  prev <- as.numeric(0:length(ys))
  for (i in seq_along(xs)) {
    cur <- numeric(length(ys) + 1L)
    cur[1L] <- i                         # column 0: delete the first i characters
    for (j in seq_along(ys)) {
      substitute <- prev[j] + (xs[i] != ys[j])
      cur[j + 1L] <- min(prev[j + 1L] + 1, cur[j] + 1, substitute)
    }
    prev <- cur
  }
  prev[length(ys) + 1L]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Levenshtein distance with insert, delete and replace.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/dynamicprogramming/editdistance/edit_distance.R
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

    cat("== Edit distance ==\n")
    show("edit_distance(\"kitten\", \"sitting\")", edit_distance("kitten", "sitting"))
    show("edit_distance(\"flaw\", \"lawn\")", edit_distance("flaw", "lawn"))
    show("edit_distance(\"\", \"abc\")", edit_distance("", "abc"))  # edge case: all inserts
    show("edit_distance(\"A\", \"a\")", edit_distance("A", "a"))    # case-sensitive
    show("edit_distance(1, \"a\")", edit_distance(1, "a"))          # error path
  })
}
