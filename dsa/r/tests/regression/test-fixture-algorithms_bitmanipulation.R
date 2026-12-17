# Regression: dsa/fixtures/regression/algorithms/bitmanipulation.json
# (count_set_bits, is_power_of_two, single_number, bitmask_subsets).
#
# Author: Animesh Kumar Dubey

more_bits_fixture <- read_fixture("algorithms/bitmanipulation.json")

test_that("bitmanipulation fixture has every key", {
  for (key in c("count_set_bits", "is_power_of_two", "single_number", "bitmask_subsets")) {
    expect_gt(length(more_bits_fixture[[key]]), 0, label = key)
  }
})

for (case in more_bits_fixture$count_set_bits) {
  test_that(paste("bitmanipulation fixture: count_set_bits n =", format(case$n, scientific = FALSE)), {
    if (identical(case$expected, "error")) {
      expect_error(count_set_bits(case$n), class = "tutorial_value_error")
    } else {
      expect_identical(count_set_bits(case$n), as.numeric(case$expected))
    }
  })
}

for (case in more_bits_fixture$is_power_of_two) {
  test_that(paste("bitmanipulation fixture: is_power_of_two n =", format(case$n, scientific = FALSE)), {
    expect_identical(is_power_of_two(case$n), case$expected)
  })
}

for (case in more_bits_fixture$single_number) {
  test_that(paste("bitmanipulation fixture: single_number", paste(unlist(case$array), collapse = ",")), {
    if (identical(case$expected, "error")) {
      expect_error(single_number(case$array), class = "tutorial_value_error")
    } else {
      expect_identical(single_number(case$array), as.numeric(case$expected))
    }
  })
}

for (case in more_bits_fixture$bitmask_subsets) {
  test_that(paste("bitmanipulation fixture: bitmask_subsets of", length(case$items), "items"), {
    if (identical(case$expected, "error")) {
      expect_error(bitmask_subsets(case$items), class = "tutorial_value_error")
    } else {
      expect_identical(bitmask_subsets(case$items), lapply(case$expected, normalize_value))
    }
  })
}
