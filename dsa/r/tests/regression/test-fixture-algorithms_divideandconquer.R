# Regression: dsa/fixtures/regression/algorithms/divideandconquer.json
# (inversions, quickselect, closest_pair, strassen).
#
# Author: Animesh Kumar Dubey

more_dac_fixture <- read_fixture("algorithms/divideandconquer.json")

test_that("divideandconquer fixture has every key", {
  for (key in c("inversions", "quickselect", "closest_pair", "strassen")) {
    expect_gt(length(more_dac_fixture[[key]]), 0, label = key)
  }
})

for (case in more_dac_fixture$inversions) {
  test_that(paste("divideandconquer fixture: inversions:", case$name), {
    result <- merge_sort_count_inversions(case$array)
    expect_identical(result$sorted, normalize_value(case$sorted))
    expect_identical(result$inversions, as.numeric(case$inversions))
  })
}

for (case in more_dac_fixture$quickselect) {
  test_that(paste("divideandconquer fixture: quickselect:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(quickselect(case$array, case$k), class = "tutorial_value_error")
    } else {
      expect_identical(quickselect(case$array, case$k), as.numeric(case$expected))
    }
  })
}

for (case in more_dac_fixture$closest_pair) {
  test_that(paste("divideandconquer fixture: closest_pair:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(closest_pair(case$points), class = "tutorial_value_error")
    } else {
      expect_identical(closest_pair(case$points), as.numeric(case$expected))
    }
  })
}

for (case in more_dac_fixture$strassen) {
  test_that(paste("divideandconquer fixture: strassen:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(strassen(case$a, case$b), class = "tutorial_value_error")
    } else {
      expected <- do.call(rbind, lapply(case$expected, normalize_value))
      expect_identical(strassen(case$a, case$b), expected)
    }
  })
}
