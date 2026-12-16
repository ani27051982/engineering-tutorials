# Regression: every case in ../fixtures/regression/linkedlist.json, replayed as an
# operation script on a fresh LinkedList (see run_ops in tests/helpers.R).

fixture <- read_fixture("linkedlist")

test_that("linkedlist.json has cases", {
  expect_gt(length(fixture$cases), 0)
})

for (case in fixture$cases) {
  test_that(paste("linkedlist fixture:", case$name), {
    actual <- run_ops(LinkedList$new(), case$ops)
    expect_script_matches(actual, case$expected, case$name, case$ops)
  })
}
