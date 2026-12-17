# Unit tests: algorithms/stringmatching/zalgorithm (z_array, z_search)
#
# Author: Animesh Kumar Dubey

test_that("z_array has z[0] = length and prefix-match lengths elsewhere", {
  expect_identical(z_array(""), numeric(0))
  expect_identical(z_array("a"), 1)
  expect_identical(z_array("aaaaa"), c(5, 4, 3, 2, 1))
  expect_identical(z_array("aabxaab"), c(7, 1, 0, 0, 3, 1, 0))
  expect_identical(z_array("aabcaabxaaaz"), c(12, 1, 0, 0, 3, 1, 0, 0, 2, 2, 1, 0))
})

test_that("z_array agrees with a direct prefix comparison", {
  set.seed(3)
  for (trial in 1:20) {
    s <- paste(sample(c("a", "b"), sample(1:20, 1), replace = TRUE), collapse = "")
    codes <- utf8ToInt(s)
    direct <- vapply(seq_along(codes), function(i) {
      k <- 0
      while (i + k <= length(codes) && codes[k + 1] == codes[i + k]) k <- k + 1
      k
    }, numeric(1))
    expect_identical(z_array(s), direct)
  }
})

test_that("z_search needs no separator, even when the text holds '$'", {
  expect_identical(z_search("a$b$a$", "a$"), c(0, 4))
  expect_identical(z_search("aaaaa", "aa"), c(0, 1, 2, 3))
  expect_identical(z_search("ab", "abc"), numeric(0))
})

test_that("z_search rejects an empty pattern", {
  expect_error(z_search("abc", ""), class = "tutorial_value_error")
  expect_error(z_array(c("a", "b")), class = "tutorial_value_error")
})
