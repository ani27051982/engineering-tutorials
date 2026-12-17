# Regression: named bugs in the string-matching lessons.
#
# Author: Animesh Kumar Dubey

more_bugs_sm_searches <- list(naive_search = naive_search, kmp_search = kmp_search,
                              rabin_karp_search = rabin_karp_search, z_search = z_search)

test_that("every search checks the last alignment (pattern == text)", {
  # Bug: loop bound `i < n - m`.
  for (name in names(more_bugs_sm_searches)) {
    expect_identical(more_bugs_sm_searches[[name]]("same", "same"), 0, label = name)
  }
})

test_that("kmp_search falls back to pi[m - 1] after a match, not to 0", {
  expect_identical(kmp_search("aaaaa", "aa"), c(0, 1, 2, 3))
  expect_identical(kmp_search("aabaabaaab", "aabaa"), c(0, 3))
})

test_that("prefix_function starts at 0, not -1", {
  expect_identical(prefix_function("abab")[1], 0)
})

test_that("rabin_karp_search verifies candidates after a hash hit", {
  # "cavsow" and "wxuuev" share a hash; without verification the result is 0 6 12.
  expect_identical(rabin_karp_search("cavsowwxuuevcavsow", "wxuuev"), 6)
})

test_that("z_array uses z[0] = length", {
  expect_identical(z_array("aaaaa")[1], 5)
})

test_that("z_search works on text that contains a would-be separator", {
  expect_identical(z_search("$a$a", "$a"), c(0, 2))
})

test_that("manacher finds even-length palindromes and the leftmost on ties", {
  expect_identical(manacher("cbbd"), "bb")
  expect_identical(manacher("babad"), "bab")
})
