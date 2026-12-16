# Regression: every case in ../fixtures/regression/queue.json, replayed as an
# operation script on a fresh Queue (see run_ops in tests/helpers.R).

fixture <- read_fixture("queue")

test_that("queue.json has cases", {
  expect_gt(length(fixture$cases), 0)
})

for (case in fixture$cases) {
  test_that(paste("queue fixture:", case$name), {
    actual <- run_ops(Queue$new(), case$ops)
    expect_script_matches(actual, case$expected, case$name, case$ops)
  })
}
