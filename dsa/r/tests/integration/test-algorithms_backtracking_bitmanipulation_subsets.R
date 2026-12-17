# Integration: backtracking subsets and bit-mask subsets list the same power
# set (in different orders), and permutations agree with the counts that
# both enumerations imply.
#
# Author: Animesh Kumar Dubey

#' A canonical key for a subset, so two orders can be compared as sets.
more_int_subset_key <- function(v) paste(v, collapse = ",")

test_that("subsets() and bitmask_subsets() give the same power set", {
  set.seed(31)
  for (trial in 1:30) {
    items <- sample(1:9, sample(0:8, 1), replace = TRUE)
    a <- vapply(subsets(items), more_int_subset_key, character(1))
    b <- vapply(bitmask_subsets(items), more_int_subset_key, character(1))
    expect_length(a, 2^length(items))
    expect_identical(sort(a, method = "radix"), sort(b, method = "radix"))
  }
})

test_that("every subset keeps the input order of its elements in both lessons", {
  items <- c(30, 10, 20)
  for (s in c(subsets(items), bitmask_subsets(items))) {
    expect_true(all(diff(match(s, items)) > 0) || length(s) < 2)
  }
})

test_that("permutations of each subset add up to the number of arrangements", {
  items <- c(4, 5, 6, 7)
  total <- sum(vapply(subsets(items), function(s) length(permutations(s)), numeric(1)))
  # sum over k of C(4, k) * k! = 1 + 4 + 12 + 24 + 24
  expect_identical(total, 65)
})
