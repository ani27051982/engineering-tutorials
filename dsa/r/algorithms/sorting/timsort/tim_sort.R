# algorithms/sorting/timsort/tim_sort.R
#
# Timsort (simplified, as in Python's and Java's sort but without galloping):
# find natural runs, extend short runs to MIN_RUN with binary insertion sort,
# and merge runs from a stack whose lengths obey Timsort's invariants.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# R note: `keys` and `pos` stay locals of `core_tim_sort_order()` and the
# nested helpers write to them with `<<-`, so R updates them in place (see the
# note in ../quicksort/quick_sort.R). `pos` carries each key's original
# position, which is how the same routine sorts numbers and records.
#
# Author: Animesh Kumar Dubey

#' Fixed minimum run length of this simplified Timsort.
#'
#' CPython derives a value in 32..64 from n so that the number of runs is a
#' power of two or slightly less; a fixed 32 keeps the lesson simple and gives
#' the same output (any correct stable merge order does).
TIM_SORT_MIN_RUN <- 32L

#' Timsort a key vector, carrying each key's original position.
#'
#' 1. From `lo`, find a natural run: non-descending (`a[i] <= a[i+1]`) or
#'    STRICTLY descending (`a[i] > a[i+1]`), which is reversed in place. A
#'    non-strict descending run is never reversed: reversing `5a 5b` would
#'    swap equal keys and break stability.
#' 2. A run shorter than `min(MIN_RUN, remaining)` is extended to that length
#'    by binary insertion sort, inserting AFTER equal keys (upper bound).
#' 3. Push `(start, length)` on the run stack and merge while the invariants
#'    fail. With lengths ..., W, Z, Y, X (X on top): if `Z <= Y + X` or
#'    `W <= Z + Y`, merge Y with the smaller of Z and X; else if `Y <= X`
#'    merge Y and X. (Checking W too is the 2015 fix for a bug found by
#'    formal verification.) The invariants keep run lengths growing at least
#'    like Fibonacci numbers down the stack, so the stack stays O(log n) deep
#'    and merges stay balanced.
#' 4. At the end, merge what remains (Y with its smaller neighbour).
#' Merges take from the LEFT run on ties, which keeps the sort stable.
#' O(n log n) worst case, O(n) on already sorted input (one run, no merge),
#' O(n) extra space for merging.
#'
#' @param keys Numeric vector of keys.
#' @return Integer vector `pos` such that `keys[pos]` is sorted, stably.
#' @keywords internal
core_tim_sort_order <- function(keys) {
  n <- length(keys)
  pos <- seq_len(n)
  run_start <- integer(0)  # the run stack: start index and length of each run
  run_len <- integer(0)

  move <- function(to, from) {  # copy slots `from` onto slots `to` (vectors)
    keys[to] <<- keys[from]
    pos[to] <<- pos[from]
  }

  # keys[lo..start-1] is sorted; insert keys[start..last] one by one.
  binary_insertion <- function(lo, last, start) {
    for (i in start:last) {
      k <- keys[i]; p <- pos[i]
      left <- lo; right <- i  # search [left, right) for the upper bound of k
      while (left < right) {
        mid <- (left + right) %/% 2L
        if (k < keys[mid]) right <- mid else left <- mid + 1L
      }
      if (left < i) move((left + 1L):i, left:(i - 1L))  # shift the tail right by one
      keys[left] <<- k; pos[left] <<- p
    }
  }

  # Merge stack entries r and r + 1 (adjacent in the vector), left wins ties.
  merge_at <- function(r) {
    s1 <- run_start[r]; l1 <- run_len[r]
    s2 <- run_start[r + 1L]; l2 <- run_len[r + 1L]
    left_k <- keys[s1:(s1 + l1 - 1L)]; left_p <- pos[s1:(s1 + l1 - 1L)]
    right_k <- keys[s2:(s2 + l2 - 1L)]; right_p <- pos[s2:(s2 + l2 - 1L)]
    i <- 1L; j <- 1L; k <- s1
    while (i <= l1 && j <= l2) {
      if (left_k[i] <= right_k[j]) {
        keys[k] <<- left_k[i]; pos[k] <<- left_p[i]; i <- i + 1L
      } else {
        keys[k] <<- right_k[j]; pos[k] <<- right_p[j]; j <- j + 1L
      }
      k <- k + 1L
    }
    # Only a left leftover needs copying; a right leftover is already in place.
    if (i <= l1) {
      keys[k:(k + l1 - i)] <<- left_k[i:l1]
      pos[k:(k + l1 - i)] <<- left_p[i:l1]
    }
    run_len[r] <<- l1 + l2
    run_start <<- run_start[-(r + 1L)]
    run_len <<- run_len[-(r + 1L)]
  }

  merge_collapse <- function() {
    while (length(run_len) > 1L) {
      y <- length(run_len) - 1L  # Y is run y, X is run y + 1 (the top)
      if ((y > 1L && run_len[y - 1L] <= run_len[y] + run_len[y + 1L]) ||
          (y > 2L && run_len[y - 2L] <= run_len[y - 1L] + run_len[y])) {
        if (run_len[y - 1L] < run_len[y + 1L]) y <- y - 1L  # merge Z and Y instead
        merge_at(y)
      } else if (run_len[y] <= run_len[y + 1L]) {
        merge_at(y)
      } else {
        break  # invariants hold
      }
    }
  }

  lo <- 1L
  while (lo <= n) {
    hi <- lo + 1L  # the run is keys[lo..hi-1]
    if (hi <= n) {
      if (keys[hi] < keys[lo]) {
        while (hi + 1L <= n && keys[hi + 1L] < keys[hi]) hi <- hi + 1L
        move(lo:hi, hi:lo)  # reverse a STRICTLY descending run
      } else {
        while (hi + 1L <= n && !(keys[hi + 1L] < keys[hi])) hi <- hi + 1L
      }
      hi <- hi + 1L
    }
    forced <- min(lo + TIM_SORT_MIN_RUN, n + 1L)
    if (hi < forced) {
      binary_insertion(lo, forced - 1L, hi)
      hi <- forced
    }
    run_start <- c(run_start, lo)
    run_len <- c(run_len, hi - lo)
    merge_collapse()
    lo <- hi
  }
  while (length(run_len) > 1L) {  # force the final collapse
    y <- length(run_len) - 1L
    if (y > 1L && run_len[y - 1L] < run_len[y + 1L]) y <- y - 1L
    merge_at(y)
  }
  pos
}

#' Timsort (simplified: MIN_RUN = 32, no galloping).
#'
#' Stable. O(n log n) worst case, O(n) on input that is already sorted or
#' made of a few long runs (the common case for real data), O(n) extra space.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' tim_sort(c(5, 6, 7, 1, 2, 3, 9, 8))  # 1 2 3 5 6 7 8 9
tim_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  a[core_tim_sort_order(a)]
}

#' Timsort of records by a numeric key (stable).
#'
#' @param records List of records.
#' @param key Function returning a record's numeric key (default: first field).
#' @return The records, reordered, as a new list.
#' @examples
#' tim_sort_by_key(list(list(5, "a"), list(5, "b"), list(4, "c")))  # (4,c) (5,a) (5,b)
tim_sort_by_key <- function(records, key = core_first_field) {
  keys <- core_sort_keys(records, key)
  as.list(records)[core_tim_sort_order(keys)]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: Timsort on small inputs, the edge cases and the error path.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/sorting/timsort/tim_sort.R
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

    cat("== Timsort ==\n")
    show("tim_sort(5, 6, 7, 1, 2, 3, 9, 8)", tim_sort(c(5, 6, 7, 1, 2, 3, 9, 8)))
    show("tim_sort(c(2, 2, 1, 1)) (duplicates)", tim_sort(c(2, 2, 1, 1)))
    show("tim_sort(1:6) (already sorted)", tim_sort(1:6))
    show("tim_sort(6:1) (reversed)", tim_sort(6:1))
    show("tim_sort(numeric(0))", tim_sort(numeric(0)))  # edge case: empty in, empty out
    # Longer than TIM_SORT_MIN_RUN, so runs are found, extended and merged.
    show(sprintf("tim_sort(100:1) is sorted (min run %d)", TIM_SORT_MIN_RUN), !is.unsorted(tim_sort(100:1)))
    records <- list(list(2, "x"), list(1, "y"), list(2, "z"))
    # Stable: the two records with key 2 keep their input order (x before z).
    show("tim_sort_by_key((2,x), (1,y), (2,z))", tim_sort_by_key(records))
    show("tim_sort(c(3, NA))", tim_sort(c(3, NA)))  # error path
  })
}
