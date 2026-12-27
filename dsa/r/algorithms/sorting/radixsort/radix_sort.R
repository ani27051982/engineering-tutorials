# algorithms/sorting/radixsort/radix_sort.R
#
# LSD radix sort, base 10: sort by the last digit, then by the tens digit,
# and so on, each pass a STABLE distribution by one digit.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Negative numbers: every key is shifted by the minimum (key - min >= 0) and
# the digits are taken from the SHIFTED key. We move whole elements (their
# positions), never rebuild numbers from digits, so nothing has to be
# un-shifted afterwards. R doubles hold the shifted keys exactly (up to
# 2^53), so keys in [-10^9, 10^9] (a shifted range of 2 * 10^9, more than a
# 32-bit integer holds) are no problem. Exact keys of opposite sign can be up
# to 2^54 apart, though; then the negatives and the rest are sorted separately.
#
# Author: Animesh Kumar Dubey

#' Radix-sort whole-number keys, returning the stable order of positions.
#'
#' One pass per decimal digit of `max - min` (at least one pass). Each pass is
#' a counting sort on that digit that places elements walking RIGHT TO LEFT
#' into the end of their digit's slot range, so equal digits keep their
#' current order. Stability of every pass is exactly why LSD radix sort works:
#' after the pass on digit d, the order is by the last d digits, and ties on
#' the new digit keep the order from the earlier digits.
#'
#' @param keys Numeric vector of whole numbers.
#' @return Integer vector `pos` such that `keys[pos]` is sorted, stably.
#' @keywords internal
core_radix_sort_order <- function(keys) {
  n <- length(keys)
  pos <- seq_len(n)
  if (n == 0L) return(pos)
  low <- min(keys)
  span <- max(keys) - low
  if (span > 2^53 - 1 && low < 0 && max(keys) >= 0) {
    # keys - low would be rounded and neighbours would tie; each part alone spans at most 2^53
    negative <- which(keys < 0)
    rest <- which(keys >= 0)
    return(c(negative[core_radix_sort_order(keys[negative])], rest[core_radix_sort_order(keys[rest])]))
  }
  place <- 1
  repeat {
    # Digit (0..9) of each element's shifted key, in the current order.
    digit <- ((keys[pos] - low) %/% place) %% 10
    counts <- tabulate(digit + 1L, nbins = 10L)
    slot_end <- cumsum(counts)  # last slot (1-based) of each digit's range
    out <- integer(n)
    for (i in n:1) {            # right to left keeps equal digits in order
      d <- digit[i] + 1L
      out[slot_end[d]] <- pos[i]
      slot_end[d] <- slot_end[d] - 1L
    }
    pos <- out
    place <- place * 10
    if (place > span) break     # every digit of the largest shifted key is used
  }
  pos
}

#' LSD radix sort (base 10) for whole numbers, negatives included.
#'
#' O(d * (n + 10)) time where d is the number of decimal digits of
#' `max - min`, O(n) extra space. Stable. Beats comparison sorts when d is
#' small compared with log2(n); needs whole-number keys (`tutorial_value_error`
#' otherwise).
#'
#' @param xs Numeric vector of whole numbers.
#' @return A new sorted numeric vector.
#' @examples
#' radix_sort(c(170, 45, 75, -90, 802, 24, 2, 66))  # -90 2 24 45 66 75 170 802
radix_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  if (any(a != floor(a))) raise_value_error("radix_sort needs whole numbers")
  a[core_radix_sort_order(a)]
}

#' Radix sort of records by a whole-number key (stable).
#'
#' @param records List of records.
#' @param key Function returning a record's whole-number key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' radix_sort_by_key(list(list(10, "a"), list(-5, "b"), list(10, "c")))  # (-5,b) (10,a) (10,c)
radix_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key, whole = TRUE)
  as.list(records)[core_radix_sort_order(keys)]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Radix sort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/radixsort/radix_sort.R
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

    cat("== Radix sort ==\n")
    show("radix_sort(170, 45, 75, -90, 802, 24, 2, 66)", radix_sort(c(170, 45, 75, -90, 802, 24, 2, 66)))
    show("radix_sort(c(2, 2, 1, 1)) (duplicates)", radix_sort(c(2, 2, 1, 1)))
    show("radix_sort(1:6) (already sorted)", radix_sort(1:6))
    show("radix_sort(6:1) (reversed)", radix_sort(6:1))
    show("radix_sort(numeric(0))", radix_sort(numeric(0)))  # edge case: empty in, empty out

    records <- list(list(2, "x"), list(1, "y"), list(2, "z"))
    # Stable: the two records with key 2 keep their input order (x before z).
    show("radix_sort_by_key((2,x), (1,y), (2,z))", radix_sort_by_key(records))
    show("radix_sort(c(3, NA))", radix_sort(c(3, NA)))  # error path
  })
}
