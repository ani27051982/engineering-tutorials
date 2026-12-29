# Regression: named tests for sorting bugs that are easy to reintroduce.
# Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

sorting_fixture <- read_fixture("algorithms/sorting.json")
core_bug_case <- function(key, name) Filter(function(case) identical(case$name, name), sorting_fixture[[key]])[[1]]

test_that("bucket_sort_maximum_lands_in_bucket_n", {
  # Bug: bucket = (x - min) * n %/% (max - min) puts the maximum in bucket n.
  case <- core_bug_case("extra_cases", "bucket: maximum appears twice")
  expect_equal(bucket_sort(case$input), normalize_value(case$expected))
  expect_equal(bucket_sort(c(0, 10, 10)), c(0, 10, 10))
})

test_that("bucket_sort_rounded_index_reaches_bucket_n", {
  # Bug: no cap. For a span above 2^52 the quotient n - n/width can be rounded up to n.
  expect_identical(bucket_sort(c(2^53, 0, 5)), c(0, 5, 2^53))
})

test_that("bucket_sort_precedence_of_integer_division", {
  # Bug (R-specific): `(x - min) * n %/% width` parses as (x - min) * (n %/% width).
  expect_equal(bucket_sort(c(5, 1, 4, 2, 3, 9, 0)), c(0, 1, 2, 3, 4, 5, 9))
})

test_that("radix_sort_negative_numbers", {
  # Bug: digits of negative keys (-45 %% 10 is 5 in R but -5 in C) or no shift by the minimum.
  case <- core_bug_case("extra_cases", "radix with negatives")
  expect_equal(radix_sort(case$input), normalize_value(case$expected))
  stable <- core_bug_case("stability_cases", "negative keys")
  expect_equal(radix_sort_by_key(stable$records), stable$expected)
})

test_that("tim_sort_reverses_non_strict_descending_run", {
  # Bug: reversing a run like 5a 5b 4c swaps the equal 5s and breaks stability.
  case <- core_bug_case("stability_cases", "descending pairs with ties")
  expect_equal(tim_sort_by_key(case$records), case$expected)
  long <- core_bug_case("extra_cases", "timsort: reverse sorted with duplicates (70)")
  expect_equal(tim_sort(long$input), normalize_value(long$expected))
})

test_that("counting_sort_forward_placement_unstable", {
  # Bug: walking the input left to right into END slots reverses equal keys.
  records <- list(list(1, "first"), list(1, "second"), list(0, "x"))
  expect_equal(counting_sort_by_key(records), list(list(0, "x"), list(1, "first"), list(1, "second")))
})

test_that("bubble_sort_no_early_exit", {
  # Bug: without the "no swap -> stop" check, sorted input still takes n - 1 passes.
  passes <- 0
  bubble_sort(1:1000, on_pass = function() passes <<- passes + 1)
  expect_equal(passes, 1)
})

test_that("merge_sort_takes_right_on_tie", {
  # Bug: `<` instead of `<=` in the merge takes the right element first on ties.
  case <- core_bug_case("stability_cases", "equal keys keep input order")
  expect_equal(merge_sort_by_key(case$records), case$expected)
})

test_that("selection_sort_and_shell_sort_on_tiny_inputs", {
  # Bug (R-specific): `1:(n - 1)` counts DOWN when n is 0 or 1 (1:0 is c(1, 0)).
  for (sort_fn in list(selection_sort, shell_sort, bubble_sort, tim_sort, radix_sort, bucket_sort)) {
    expect_equal(sort_fn(numeric(0)), numeric(0))
    expect_equal(sort_fn(5), 5)
  }
})
