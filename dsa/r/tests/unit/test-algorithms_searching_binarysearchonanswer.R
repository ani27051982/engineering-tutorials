# Unit tests: algorithms/searching/binarysearchonanswer (integer_sqrt, ship_within_days, min_eating_speed)
#
# Author: Animesh Kumar Dubey

test_that("integer_sqrt is floor(sqrt(n))", {
  for (n in c(0:50, 99, 100, 101, 2^40)) expect_equal(integer_sqrt(n), floor(sqrt(n)))
  expect_error(integer_sqrt(-1), class = "tutorial_value_error")
  expect_error(integer_sqrt(2.5), class = "tutorial_value_error")
})

test_that("ship_within_days finds the minimum capacity", {
  expect_equal(ship_within_days(1:10, 5), 15)
  expect_equal(ship_within_days(c(3, 2, 2, 4, 1, 4), 3), 6)
  expect_equal(ship_within_days(c(5, 5, 5), 3), 5)   # never below the heaviest package
  expect_equal(ship_within_days(c(5, 5, 5), 1), 15)  # everything in one day
  expect_equal(ship_within_days(c(1, 2, 3), 10), 3)
})

test_that("ship_within_days agrees with a linear scan over capacities", {
  set.seed(4)
  for (trial in 1:20) {
    w <- sample(1:9, sample(1:8, 1), replace = TRUE)
    days <- sample(1:length(w), 1)
    capacity <- max(w)
    while (core_ship_days_needed(w, capacity) > days) capacity <- capacity + 1
    expect_equal(ship_within_days(w, days), capacity)
  }
})

test_that("ship_within_days rejects invalid input", {
  expect_error(ship_within_days(numeric(0), 1), class = "tutorial_value_error")
  expect_error(ship_within_days(c(1, 2), 0), class = "tutorial_value_error")
  expect_error(ship_within_days(c(0, 1), 1), class = "tutorial_value_error")
  expect_error(ship_within_days(c(1.5, 1), 1), class = "tutorial_value_error")
})

test_that("min_eating_speed finds the slowest sufficient speed", {
  expect_equal(min_eating_speed(c(3, 6, 7, 11), 8), 4)
  expect_equal(min_eating_speed(c(30, 11, 23, 4, 20), 5), 30)
  expect_equal(min_eating_speed(c(30, 11, 23, 4, 20), 6), 23)
  expect_equal(min_eating_speed(c(5, 5), 10), 1)
  expect_equal(min_eating_speed(1e9, 2), 5e8)
})

test_that("min_eating_speed rejects invalid input", {
  expect_error(min_eating_speed(c(3, 3), 1), class = "tutorial_value_error")
  expect_error(min_eating_speed(numeric(0), 3), class = "tutorial_value_error")
  expect_error(min_eating_speed(0, 1), class = "tutorial_value_error")
  expect_error(min_eating_speed(c(1, 2), -1), class = "tutorial_value_error")
})
