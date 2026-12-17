# algorithms/sorting/countingsort/counting_sort.R
#
# Counting sort: count each whole-number value, then write the values back
# in order. No comparisons.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Counting sort for whole numbers.
#'
#' Counts how often each value occurs, then writes the values back in order.
#' No comparisons, so it beats the O(n log n) bound: O(n + k) time and O(k)
#' space, where k = max - min + 1. Only sensible when k is not much larger
#' than n (ages, scores, small ids).
#'
#' @param xs Numeric vector of whole numbers.
#' @return A new sorted numeric vector.
#' @examples
#' counting_sort(c(3, -1, 3, 0))  # -1 0 3 3
counting_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  if (length(a) <= 1L) return(a)
  if (any(a != floor(a))) raise_value_error("counting_sort needs whole numbers")
  low <- min(a)
  counts <- integer(max(a) - low + 1)
  # Shift by `low` so negative values map to valid (1-based) buckets.
  for (x in a) counts[x - low + 1] <- counts[x - low + 1] + 1L
  out <- numeric(length(a))
  k <- 0L
  for (bucket in seq_along(counts)) {
    for (rep in seq_len(counts[bucket])) {
      k <- k + 1L
      out[k] <- bucket - 1 + low
    }
  }
  out
}

#' Counting sort of records by a whole-number key (stable).
#'
#' The textbook stable version: count each key (offset by the minimum), turn
#' the counts into prefix sums (the LAST slot of each key's range), then walk
#' the input RIGHT TO LEFT, putting each record into its key's last free slot.
#' Walking right to left is what keeps equal keys in input order; walking
#' left to right with end slots would reverse them. O(n + k) time and space,
#' k = max - min + 1.
#'
#' @param records List of records.
#' @param key Function returning a record's whole-number key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' counting_sort_by_key(list(list(3, "a"), list(1, "b"), list(3, "c")))  # (1,b) (3,a) (3,c)
counting_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key, whole = TRUE)
  n <- length(keys)
  if (n == 0L) return(list())
  low <- min(keys)
  counts <- integer(max(keys) - low + 1)
  for (k in keys) counts[k - low + 1] <- counts[k - low + 1] + 1L
  slot_end <- cumsum(counts)  # slot_end[b] = last output slot for key b + low - 1
  pos <- integer(n)
  for (i in n:1) {
    b <- keys[i] - low + 1
    pos[slot_end[b]] <- i
    slot_end[b] <- slot_end[b] - 1L
  }
  as.list(records)[pos]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Counting sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/countingsort/counting_sort.R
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

    cat("== Counting sort ==\n")
    show("counting_sort(3, -1, 3, 0)", counting_sort(c(3, -1, 3, 0)))
    show("counting_sort(c(2, 2, 1, 1)) (duplicates)", counting_sort(c(2, 2, 1, 1)))
    show("counting_sort(1:6) (already sorted)", counting_sort(1:6))
    show("counting_sort(6:1) (reversed)", counting_sort(6:1))
    show("counting_sort(numeric(0))", counting_sort(numeric(0)))  # edge case: empty in, empty out
    show("counting_sort(c(1.5, 2))", counting_sort(c(1.5, 2)))  # error path: whole numbers only
    records <- list(list(2, "x"), list(1, "y"), list(2, "z"))
    # Stable: the two records with key 2 keep their input order (x before z).
    show("counting_sort_by_key((2,x), (1,y), (2,z))", counting_sort_by_key(records))
    show("counting_sort(c(3, NA))", counting_sort(c(3, NA)))  # error path
  })
}
