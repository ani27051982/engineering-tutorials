# Regression: dsa/fixtures/regression/algorithms/greedy.json
# (activity_selection, fractional_knapsack, huffman, job_sequencing).
# A fixture value of "error" means the call must fail with a tutorial error.
#
# Author: Animesh Kumar Dubey

more_greedy_fixture <- read_fixture("algorithms/greedy.json")

test_that("greedy fixture has every key", {
  for (key in c("activity_selection", "fractional_knapsack", "huffman", "job_sequencing")) {
    expect_gt(length(more_greedy_fixture[[key]]), 0, label = key)
  }
})

for (case in more_greedy_fixture$activity_selection) {
  test_that(paste("greedy fixture: activity_selection:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(activity_selection(case$activities), class = "tutorial_value_error")
    } else {
      expect_identical(activity_selection(case$activities), normalize_value(case$expected))
    }
  })
}

for (case in more_greedy_fixture$fractional_knapsack) {
  test_that(paste("greedy fixture: fractional_knapsack:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(fractional_knapsack(case$weights, case$values, case$capacity),
                   class = "tutorial_value_error")
    } else {
      actual <- fractional_knapsack(case$weights, case$values, case$capacity)
      expect_lte(abs(actual - case$expected), 1e-6)
    }
  })
}

for (case in more_greedy_fixture$huffman) {
  test_that(paste("greedy fixture: huffman:", case$name), {
    if (identical(case$codes, "error")) {
      expect_identical(case$total_bits, "error")
      expect_error(huffman_codes(case$frequencies), class = "tutorial_value_error")
      expect_error(huffman_total_bits(case$frequencies), class = "tutorial_value_error")
    } else {
      expected <- vapply(case$codes, function(p) p[[2]], character(1))
      names(expected) <- vapply(case$codes, function(p) p[[1]], character(1))
      expect_identical(huffman_codes(case$frequencies), expected)
      expect_identical(huffman_total_bits(case$frequencies), as.numeric(case$total_bits))
    }
  })
}

for (case in more_greedy_fixture$job_sequencing) {
  test_that(paste("greedy fixture: job_sequencing:", case$name), {
    if (identical(case$expected, "error")) {
      expect_error(job_sequencing(case$jobs), class = "tutorial_value_error")
    } else {
      result <- job_sequencing(case$jobs)
      expect_identical(result$profit, as.numeric(case$expected$profit))
      expect_identical(result$count, as.numeric(case$expected$count))
      expect_identical(result$schedule, as.character(unlist(case$expected$schedule)))
    }
  })
}
