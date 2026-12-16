# Regression: every case in ../fixtures/regression/binarysearchtree.json, replayed as an
# operation script on a fresh BinarySearchTree (see run_ops in tests/helpers.R).

fixture <- read_fixture("binarysearchtree")

test_that("binarysearchtree.json has cases", {
  expect_gt(length(fixture$cases), 0)
})

for (case in fixture$cases) {
  test_that(paste("binarysearchtree fixture:", case$name), {
    actual <- run_ops(BinarySearchTree$new(), case$ops)
    expect_script_matches(actual, case$expected, case$name, case$ops)
  })
}
