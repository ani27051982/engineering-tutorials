# Regression: dsa/fixtures/regression/algorithms/slidingwindow.json
# (max_sum_subarray, longest_substring_without_repeats, minimum_window_substring).
#
# Author: Animesh Kumar Dubey

more_sw_fixture <- read_fixture("algorithms/slidingwindow.json")

test_that("slidingwindow fixture has every key", {
  for (key in c("max_sum_subarray", "longest_substring_without_repeats", "minimum_window_substring")) {
    expect_gt(length(more_sw_fixture[[key]]), 0, label = key)
  }
})

for (case in more_sw_fixture$max_sum_subarray) {
  test_that(paste("slidingwindow fixture: max_sum_subarray:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(max_sum_subarray(case$array, case$k), class = "tutorial_value_error")
    } else {
      expect_identical(max_sum_subarray(case$array, case$k), as.numeric(case$expected))
    }
  })
}

for (case in more_sw_fixture$longest_substring_without_repeats) {
  test_that(sprintf("slidingwindow fixture: longest_substring_without_repeats('%s')", case$text), {
    result <- longest_substring_without_repeats(case$text)
    expect_identical(result, case$substring)
    expect_equal(nchar(result), case$length)
  })
}

for (case in more_sw_fixture$minimum_window_substring) {
  test_that(sprintf("slidingwindow fixture: minimum_window_substring('%s', '%s')", case$s, case$t), {
    expect_identical(minimum_window_substring(case$s, case$t), case$expected)
  })
}
