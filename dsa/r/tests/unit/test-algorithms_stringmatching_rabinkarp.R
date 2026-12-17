# Unit tests: algorithms/stringmatching/rabinkarp (rabin_karp_hash, rabin_karp_search)
#
# Author: Animesh Kumar Dubey

test_that("rabin_karp_hash is the base-256 polynomial mod 1e9+7", {
  expect_identical(rabin_karp_hash(""), 0)
  expect_identical(rabin_karp_hash("a"), 97)
  expect_identical(rabin_karp_hash("ab"), 97 * 256 + 98)
  expect_identical(rabin_karp_hash("hello world"), 789966216)
})

test_that("rabin_karp_search verifies hash hits", {
  expect_identical(rabin_karp_hash("cavsow"), rabin_karp_hash("wxuuev"))   # a real collision
  expect_identical(rabin_karp_search("cavsowwxuuevcavsow", "wxuuev"), 6)
})

test_that("the rolling hash equals a fresh hash of every window", {
  text <- "the quick brown fox jumps over the lazy dog"
  for (m in c(1, 3, 7)) {
    for (i in 0:(nchar(text) - m)) {
      window <- substr(text, i + 1, i + m)
      expect_true(i %in% rabin_karp_search(text, window))
    }
  }
})

test_that("rabin_karp_search handles overlaps, no match and errors", {
  expect_identical(rabin_karp_search("aaaaa", "aa"), c(0, 1, 2, 3))
  expect_identical(rabin_karp_search("ab", "abc"), numeric(0))
  expect_error(rabin_karp_search("abc", ""), class = "tutorial_value_error")
  expect_error(rabin_karp_hash(3), class = "tutorial_value_error")
})
