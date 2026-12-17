# Unit tests: algorithms/sorting/timsort (tim_sort, tim_sort_by_key)
# The shared sorting contract lives in test_sort_contract() in tests/helpers.R.
#
# Author: Animesh Kumar Dubey

test_sort_contract(tim_sort, "tim_sort")

test_that("tim_sort sorts inputs longer than one run (merge path)", {
  set.seed(11)
  for (n in c(31, 32, 33, 64, 65, 200, 1000)) {
    xs <- sample(-100:100, n, replace = TRUE)
    expect_equal(tim_sort(xs), as.numeric(sort(xs)))
  }
})

test_that("tim_sort handles natural runs: sorted, reversed and sawtooth", {
  expect_equal(tim_sort(1:300), as.numeric(1:300))
  expect_equal(tim_sort(300:1), as.numeric(1:300))
  saw <- rep(c(1:40, 40:1), 5)
  expect_equal(tim_sort(saw), as.numeric(sort(saw)))
})

test_that("tim_sort_by_key does not reverse a non-strict descending run", {
  records <- list(list(5, "a"), list(5, "b"), list(4, "c"), list(4, "d"))
  expect_identical(tim_sort_by_key(records), list(list(4, "c"), list(4, "d"), list(5, "a"), list(5, "b")))
})

test_that("tim_sort_by_key is stable across merges", {
  set.seed(3)
  keys <- sample(1:5, 150, replace = TRUE)
  records <- lapply(seq_along(keys), function(i) list(keys[i], i))
  sorted <- tim_sort_by_key(records)
  got <- t(vapply(sorted, function(r) c(r[[1]], r[[2]]), numeric(2)))
  expect_false(is.unsorted(got[, 1]))
  for (k in 1:5) expect_false(is.unsorted(got[got[, 1] == k, 2]))  # input order kept inside each key
})
