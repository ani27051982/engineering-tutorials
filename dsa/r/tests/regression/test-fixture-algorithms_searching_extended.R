# Regression: the searching lessons against the keys of
# dsa/fixtures/regression/algorithms/searching.json that
# test-fixture-algorithms_searching.R (binary_search and lower_bound on
# "cases") does not cover. "error" in a fixture means the call must fail.
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/searching.json")

#' Expect a fixture value: either an error ("error") or an exact number.
core_expect_search_result <- function(call, expected, label) {
  if (identical(expected, "error")) {
    expect_error(force(call), class = "tutorial_error", label = label)
  } else {
    expect_equal(call, expected, label = label)
  }
}

sorted_searches <- c("jump_search", "interpolation_search", "exponential_search")

for (case in fixture$cases) {
  test_that(paste("searching cases (jump, interpolation, exponential):", case$name), {
    for (name in sorted_searches) {
      expect_equal(get(name)(case$array, case$target), case$binary_search, label = paste(name, case$name))
    }
  })
}

test_that("searching sorted_search_algorithms names the four sorted searches", {
  expect_setequal(unlist(fixture$sorted_search_algorithms), c("binary_search", sorted_searches))
})

for (case in fixture$sorted_search) {
  test_that(paste("searching sorted_search:", case$name), {
    for (name in unlist(fixture$sorted_search_algorithms)) {
      expect_equal(get(name)(case$array, case$target), case$expected, label = paste(name, case$name))
    }
    expect_equal(lower_bound(case$array, case$target), case$lower_bound)
  })
}

for (case in fixture$linear_search) {
  test_that(paste("searching linear_search:", case$name), {
    expect_equal(linear_search(case$array, case$target), case$expected)
  })
}

for (case in fixture$search_rotated) {
  test_that(paste("searching search_rotated:", case$name), {
    expect_equal(search_rotated(case$array, case$target), case$expected)
  })
}

for (case in fixture$ternary_search) {
  test_that(paste("searching ternary_search:", case$name), {
    core_expect_search_result(ternary_search(case$array), case$expected, case$name)
  })
}

for (case in fixture$integer_sqrt) {
  test_that(paste("searching integer_sqrt:", format(case$n, scientific = FALSE)), {
    core_expect_search_result(integer_sqrt(case$n), case$expected, format(case$n, scientific = FALSE))
  })
}

for (case in fixture$ship_within_days) {
  test_that(paste("searching ship_within_days:", case$name), {
    core_expect_search_result(ship_within_days(case$weights, case$days), case$expected, case$name)
  })
}

for (case in fixture$min_eating_speed) {
  test_that(paste("searching min_eating_speed:", case$name), {
    core_expect_search_result(min_eating_speed(case$piles, case$h), case$expected, case$name)
  })
}
