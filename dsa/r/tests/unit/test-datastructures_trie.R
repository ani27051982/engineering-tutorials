# Unit tests: datastructures/trie (Trie)
#
# Author: Animesh Kumar Dubey

test_that("an empty trie stores nothing, not even the empty prefix", {
  t <- Trie$new()
  expect_equal(t$size(), 0)
  expect_equal(t$node_count(), 1)
  expect_false(t$search(""))
  expect_false(t$starts_with(""))
  expect_equal(t$count_prefix(""), 0)
  expect_equal(t$autocomplete(""), character(0))
  expect_false(t$delete("a"))
})

test_that("insert, search and starts_with distinguish words from prefixes", {
  t <- Trie$new()
  expect_true(t$insert("car"))
  expect_false(t$insert("car"))
  expect_true(t$insert("cart"))
  expect_true(t$search("car"))
  expect_false(t$search("ca"))
  expect_true(t$starts_with("ca"))
  expect_true(t$starts_with("cart"))
  expect_false(t$starts_with("carts"))
  expect_equal(t$size(), 2)
  expect_equal(t$node_count(), 5)        # root + c, ca, car, cart
})

test_that("count_prefix counts stored words below a prefix", {
  t <- Trie$new()
  for (w in c("apple", "app", "apply", "ape", "bat")) t$insert(w)
  expect_equal(t$count_prefix("ap"), 4)
  expect_equal(t$count_prefix("app"), 3)
  expect_equal(t$count_prefix(""), 5)
  expect_equal(t$count_prefix("c"), 0)
})

test_that("autocomplete is sorted by character code, prefix word first", {
  t <- Trie$new()
  for (w in c("ban", "b", "Band", "banana", "bandit", "apple")) t$insert(w)
  expect_equal(t$autocomplete(""), c("Band", "apple", "b", "ban", "banana", "bandit"))
  expect_equal(t$autocomplete("ban"), c("ban", "banana", "bandit"))
  expect_equal(t$autocomplete("x"), character(0))
})

test_that("delete prunes dead branches and keeps shared prefixes", {
  t <- Trie$new()
  for (w in c("an", "ant", "apply")) t$insert(w)
  nodes_before <- t$node_count()          # root a an ant ap app appl apply = 8
  expect_equal(nodes_before, 8)
  expect_true(t$delete("apply"))
  expect_false(t$starts_with("ap"))
  expect_equal(t$node_count(), 4)
  expect_true(t$delete("an"))             # "an" is a prefix of "ant": node stays
  expect_true(t$search("ant"))
  expect_false(t$search("an"))
  expect_equal(t$node_count(), 4)
  expect_false(t$delete("an"))
  expect_true(t$delete("ant"))
  expect_equal(t$node_count(), 1)
  expect_equal(t$size(), 0)
})

test_that("the empty string is a word stored at the root", {
  t <- Trie$new()
  expect_true(t$insert(""))
  expect_true(t$search(""))
  expect_equal(t$size(), 1)
  expect_equal(t$node_count(), 1)
  expect_equal(t$autocomplete(""), "")
  expect_true(t$delete(""))
  expect_false(t$search(""))
})

test_that("any printable ASCII character works, and arguments must be strings", {
  t <- Trie$new()
  for (w in c("a-b", "a b", "A.B", "a1")) t$insert(w)
  expect_equal(t$autocomplete("a"), c("a b", "a-b", "a1"))
  expect_error(t$insert(1), class = "tutorial_value_error")
  expect_error(t$search(c("a", "b")), class = "tutorial_value_error")
  expect_error(t$starts_with(NA_character_), class = "tutorial_value_error")
})
