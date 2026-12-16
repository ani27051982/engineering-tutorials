# Regression: every case in ../fixtures/regression/stack.json, replayed as an
# operation script on a fresh Stack (see run_ops in tests/helpers.R).

fixture <- read_fixture("stack")

test_that("stack.json has cases", {
  expect_gt(length(fixture$cases), 0)
})

for (case in fixture$cases) {
  test_that(paste("stack fixture:", case$name), {
    actual <- run_ops(Stack$new(), case$ops)
    expect_script_matches(actual, case$expected, case$name, case$ops)
  })
}
