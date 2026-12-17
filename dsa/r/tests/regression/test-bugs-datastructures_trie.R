# Regression: named bugs in the trie (contract section 8).
#
# Author: Animesh Kumar Dubey

test_that("trie_delete_prunes_dead_branches", {
  t <- Trie$new()
  t$insert("apply"); t$insert("ape")
  t$delete("apply")
  expect_false(t$starts_with("appl"))     # an unpruned branch would still say TRUE
  expect_false(t$starts_with("app"))
  expect_true(t$starts_with("ap"))
  expect_equal(t$node_count(), 4)         # root, a, ap, ape
})

test_that("trie_delete_prefix_word_keeps_longer_words", {
  t <- Trie$new()
  t$insert("an"); t$insert("ant")
  t$delete("an")
  expect_true(t$search("ant"))
  expect_true(t$starts_with("an"))
  expect_equal(t$autocomplete("a"), "ant")
})

test_that("trie_empty_string_word", {
  t <- Trie$new()
  expect_false(t$starts_with(""))         # nothing stored yet
  t$insert("")
  expect_true(t$starts_with(""))
  expect_equal(t$count_prefix(""), 1)
  expect_equal(t$node_count(), 1)         # stored at the root, no new node
})
