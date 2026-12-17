# Unit tests: algorithms/twopointers/validpalindrome (is_palindrome)
#
# Author: Animesh Kumar Dubey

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
