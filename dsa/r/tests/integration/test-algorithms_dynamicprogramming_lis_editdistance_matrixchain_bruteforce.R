# Integration: the new dynamic programming lessons (LIS, edit distance,
# matrix chain) cross-checked against brute force on small seeded inputs.
#
# Author: Animesh Kumar Dubey

#' Longest strictly increasing subsequence by trying every subset of positions.
more_int_brute_lis <- function(xs) {
  n <- length(xs)
  best <- 0
  for (mask in seq_len(2^n) - 1) {
    picked <- xs[bitwAnd(mask, 2^(seq_len(n) - 1)) != 0]
    if (length(picked) > best && all(diff(picked) > 0)) best <- length(picked)
  }
  best
}

#' Levenshtein distance by plain recursion (exponential, fine for short strings).
more_int_brute_edit <- function(a, b) {
  if (length(a) == 0) return(length(b))
  if (length(b) == 0) return(length(a))
  min(more_int_brute_edit(a[-1], b) + 1,
      more_int_brute_edit(a, b[-1]) + 1,
      more_int_brute_edit(a[-1], b[-1]) + (a[1] != b[1]))
}

#' Matrix chain cost by trying every split recursively (no memo).
more_int_brute_chain <- function(d, i, j) {
  if (i == j) return(0)
  min(vapply(i:(j - 1), function(k) {
    more_int_brute_chain(d, i, k) + more_int_brute_chain(d, k + 1, j) + d[i] * d[k + 1] * d[j + 1]
  }, numeric(1)))
}

test_that("lis_length and lis_sequence match brute force", {
  set.seed(123)
  for (trial in 1:40) {
    xs <- sample(-6:6, sample(0:10, 1), replace = TRUE)
    best <- more_int_brute_lis(xs)
    expect_identical(lis_length(xs), as.numeric(best))
    expect_length(lis_sequence(xs), best)
  }
})

test_that("edit_distance matches the plain recursion", {
  set.seed(456)
  for (trial in 1:40) {
    a <- sample(c("a", "b", "c"), sample(0:5, 1), replace = TRUE)
    b <- sample(c("a", "b", "c"), sample(0:5, 1), replace = TRUE)
    expect_identical(edit_distance(paste(a, collapse = ""), paste(b, collapse = "")),
                     as.numeric(more_int_brute_edit(a, b)))
  }
})

test_that("matrix_chain cost matches trying every parenthesisation", {
  set.seed(789)
  for (trial in 1:30) {
    dims <- sample(1:12, sample(2:7, 1), replace = TRUE)
    n <- length(dims) - 1
    expect_identical(matrix_chain(dims)$cost, as.numeric(more_int_brute_chain(dims, 1, n)))
  }
})

test_that("edit_distance is at least the length difference and at most the longer length", {
  expect_identical(edit_distance("abc", "abcdef"), 3)
  expect_lte(edit_distance("kitten", "sitting"), 7)
})
