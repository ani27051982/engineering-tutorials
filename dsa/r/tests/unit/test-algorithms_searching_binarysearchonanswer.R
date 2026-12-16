# Unit tests: algorithms/searching/binarysearchonanswer (integer_sqrt)

test_that("integer_sqrt is floor(sqrt(n))", {
  for (n in c(0:50, 99, 100, 101, 2^40)) expect_equal(integer_sqrt(n), floor(sqrt(n)))
  expect_error(integer_sqrt(-1), class = "tutorial_value_error")
  expect_error(integer_sqrt(2.5), class = "tutorial_value_error")
})
