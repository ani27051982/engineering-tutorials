# Regression: every case in ../fixtures/regression/array.json, replayed as an
# operation script on a fresh DynamicArray (see run_ops in tests/helpers.R).

fixture <- read_fixture("array")

test_that("array.json has cases", {
  expect_gt(length(fixture$cases), 0)
})

for (case in fixture$cases) {
  test_that(paste("array fixture:", case$name), {
    actual <- run_ops(DynamicArray$new(), case$ops)
    expect_script_matches(actual, case$expected, case$name, case$ops)
  })
}
