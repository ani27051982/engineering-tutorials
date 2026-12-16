# Unit tests: algorithms/twopointers

test_that("pair_sum returns 0-based indices or an empty vector", {
  expect_equal(pair_sum(c(1, 2, 4, 7, 11, 15), 15), c(2, 4))
  expect_equal(pair_sum(c(1, 2, 3), 7), integer(0))
  expect_equal(pair_sum(numeric(0), 0), integer(0))
  expect_equal(pair_sum(c(5), 10), integer(0))  # one element cannot pair with itself
})

test_that("remove_duplicates keeps one copy of each value and leaves the input alone", {
  xs <- c(0, 0, 1, 1, 1, 2)
  expect_equal(remove_duplicates(xs), c(0, 1, 2))
  expect_equal(xs, c(0, 0, 1, 1, 1, 2))
  expect_equal(remove_duplicates(numeric(0)), numeric(0))
})

test_that("is_palindrome ignores case and non-alphanumerics", {
  expect_true(is_palindrome("A man, a plan, a canal: Panama"))
  expect_false(is_palindrome("race a car"))
  expect_true(is_palindrome(""))
  expect_true(is_palindrome(".,!"))
  expect_true(is_palindrome("No 'x' in Nixon"))
  expect_true(is_palindrome("1a2 2A1"))
  expect_error(is_palindrome(c("a", "b")), class = "tutorial_value_error")
})

test_that("is_palindrome counts only ASCII letters and digits", {
  expect_true(is_palindrome("abéba"))  # the accented letter is skipped
})

test_that("max_area moves the shorter side", {
  expect_equal(max_area(c(1, 8, 6, 2, 5, 4, 8, 3, 7)), 49)
  expect_equal(max_area(c(1, 1)), 1)
  expect_equal(max_area(c(2)), 0)
  expect_equal(max_area(numeric(0)), 0)
})

test_that("max_area matches brute force on random input", {
  set.seed(3)
  for (trial in 1:20) {
    h <- sample(0:20, sample(2:15, 1), replace = TRUE)
    brute <- 0
    for (i in seq_along(h)) for (j in seq_along(h)) if (i < j) brute <- max(brute, (j - i) * min(h[i], h[j]))
    expect_equal(max_area(h), brute)
  }
})
