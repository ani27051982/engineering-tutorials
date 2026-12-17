# Unit tests: algorithms/stringmatching/manacher (manacher)
#
# Author: Animesh Kumar Dubey

test_that("manacher finds odd and even palindromes", {
  expect_identical(manacher("cbbd"), "bb")
  expect_identical(manacher("forgeeksskeegfor"), "geeksskeeg")
  expect_identical(manacher("abaxyzzyxf"), "xyzzyx")
  expect_identical(manacher("aaaa"), "aaaa")
})

test_that("manacher returns the leftmost palindrome on ties", {
  expect_identical(manacher("babad"), "bab")
  expect_identical(manacher("abcde"), "a")
  expect_identical(manacher("Aa"), "A")
})

test_that("manacher agrees with brute force on random strings", {
  set.seed(17)
  for (trial in 1:25) {
    s <- paste(sample(c("a", "b", "c"), sample(1:14, 1), replace = TRUE), collapse = "")
    n <- nchar(s)
    best <- ""
    for (len in n:1) {
      for (i in seq_len(n - len + 1)) {
        sub <- substr(s, i, i + len - 1)
        if (sub == intToUtf8(rev(utf8ToInt(sub)))) { best <- sub; break }
      }
      if (nzchar(best)) break
    }
    expect_identical(manacher(s), best)
  }
})

test_that("manacher handles the empty string and characters like '#'", {
  expect_identical(manacher(""), "")
  expect_identical(manacher("#a#"), "#a#")
  expect_error(manacher(NULL), class = "tutorial_value_error")
})
