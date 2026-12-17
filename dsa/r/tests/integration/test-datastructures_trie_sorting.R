# Integration (DS): trie autocomplete equals filtering a sorted word list.
# The reference list is sorted with sort(method = "radix"), which is byte
# (C-locale) order, the order autocomplete promises ("B" < "a" < "ab").
#
# Author: Animesh Kumar Dubey

test_that("autocomplete equals the sorted words that start with the prefix", {
  set.seed(201)
  alphabet <- c("a", "b", "c", "A", "B")
  random_word <- function() paste0(sample(alphabet, sample(0:6, 1), replace = TRUE), collapse = "")
  for (trial in 1:10) {
    words <- unique(vapply(1:80, function(k) random_word(), ""))
    t <- Trie$new()
    for (w in words) t$insert(w)
    sorted_words <- sort(words, method = "radix")
    prefixes <- c("", unique(substr(words, 1, 2)), "zz")
    for (p in prefixes) {
      expected <- sorted_words[startsWith(sorted_words, p)]
      expect_equal(t$autocomplete(p), expected)
      expect_equal(t$count_prefix(p), length(expected))
      expect_equal(t$starts_with(p), length(expected) > 0)
    }
  }
})

test_that("after deleting half the words, autocomplete and node_count still agree with the list", {
  set.seed(202)
  words <- unique(vapply(1:60, function(k) paste0(sample(letters[1:4], sample(1:5, 1), replace = TRUE), collapse = ""), ""))
  t <- Trie$new()
  for (w in words) t$insert(w)
  gone <- sample(words, length(words) %/% 2)
  for (w in gone) expect_true(t$delete(w))
  kept <- sort(setdiff(words, gone), method = "radix")
  expect_equal(t$autocomplete(""), kept)
  # node_count = 1 + number of distinct non-empty prefixes of the kept words.
  prefixes <- unique(unlist(lapply(kept, function(w) substring(w, 1, seq_len(nchar(w))))))
  expect_equal(t$node_count(), 1 + length(prefixes))
})
