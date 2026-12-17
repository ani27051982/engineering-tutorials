# algorithms/sorting/insertionsort/insertion_sort.R
#
# Insertion sort: grow a sorted prefix one element at a time.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Insertion sort.
#'
#' Grows a sorted prefix one element at a time, shifting larger elements one
#' place right to open a gap. Stable. O(n^2) time in general, O(n) when the
#' input is already (nearly) sorted, O(1) extra space. The best choice for
#' tiny or almost-sorted inputs.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' insertion_sort(c(3, 1, 2))  # 1 2 3
insertion_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  for (i in seq_along(a)[-1]) {
    key <- a[i]
    j <- i - 1L
    # Invariant: a[1..i-1] is sorted; slide `key` left until it fits.
    while (j >= 1L && a[j] > key) {
      a[j + 1L] <- a[j]
      j <- j - 1L
    }
    a[j + 1L] <- key
  }
  a
}

#' Insertion sort of records by a numeric key (stable).
#'
#' The same algorithm as `insertion_sort()`, run on the keys while each key's
#' original position travels with it; the records are then returned in the
#' order of those positions. Elements shift only past STRICTLY greater keys,
#' so records with equal keys keep their input order. O(n^2) time, O(n) best
#' case, O(n) extra space for the keys and positions.
#'
#' @param records List of records, e.g. `list(list(2, "a"), list(1, "b"))`.
#' @param key Function returning a record's numeric key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' insertion_sort_by_key(list(list(2, "x"), list(1, "y"), list(2, "z")))  # (1,y) (2,x) (2,z)
insertion_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key)
  pos <- seq_along(keys)
  for (i in seq_along(keys)[-1]) {
    k <- keys[i]
    p <- pos[i]
    j <- i - 1L
    while (j >= 1L && keys[j] > k) {  # strictly greater: equal keys stay put
      keys[j + 1L] <- keys[j]
      pos[j + 1L] <- pos[j]
      j <- j - 1L
    }
    keys[j + 1L] <- k
    pos[j + 1L] <- p
  }
  as.list(records)[pos]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Insertion sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/insertionsort/insertion_sort.R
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

    cat("== Insertion sort ==\n")
    show("insertion_sort(5, 2, 4, 6, 1, 3)", insertion_sort(c(5, 2, 4, 6, 1, 3)))
    show("insertion_sort(c(2, 2, 1, 1)) (duplicates)", insertion_sort(c(2, 2, 1, 1)))
    show("insertion_sort(1:6) (already sorted)", insertion_sort(1:6))
    show("insertion_sort(6:1) (reversed)", insertion_sort(6:1))
    show("insertion_sort(numeric(0))", insertion_sort(numeric(0)))  # edge case: empty in, empty out

    records <- list(list(2, "x"), list(1, "y"), list(2, "z"))
    # Stable: the two records with key 2 keep their input order (x before z).
    show("insertion_sort_by_key((2,x), (1,y), (2,z))", insertion_sort_by_key(records))
    show("insertion_sort(c(3, NA))", insertion_sort(c(3, NA)))  # error path
  })
}
