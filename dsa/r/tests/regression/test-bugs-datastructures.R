# Regression: named tests for datastructures bugs that are easy to reintroduce.
# Each test name says which bug it guards against. A new lesson adds its own
# test-bugs-datastructures_<topic>.R file instead of editing this one.
#
# Author: Animesh Kumar Dubey

test_that("queue wrap-then-grow keeps FIFO order", {
  # Bug: growing by copying the raw buffer leaves the wrapped tail in front.
  q <- Queue$new()
  for (x in 1:4) q$enqueue(x)
  q$dequeue(); q$dequeue(); q$dequeue()
  for (x in 5:7) q$enqueue(x)     # buffer is now full and wrapped: 5 6 7 4
  q$enqueue(8)                    # forces the grow
  out <- c()
  while (!q$is_empty()) out <- c(out, q$dequeue())
  expect_equal(out, 4:8)
})

test_that("BST remove of the root with two children uses the in-order successor", {
  # Bug: replacing the root with its predecessor, or losing the successor's right subtree.
  t <- BinarySearchTree$new()
  for (x in c(50, 30, 70, 60, 80, 65)) t$insert(x)
  expect_true(t$remove(50))
  expect_equal(t$preorder(), c(60, 30, 70, 65, 80))
  expect_equal(t$inorder(), c(30, 60, 65, 70, 80))
  expect_equal(t$size(), 5)
})

test_that("BST built from 3,000 sorted keys does not overflow R's C stack", {
  # Bug: a recursive height()/inorder() on a degenerate (chain-shaped) tree
  # fails after about a thousand nested calls in R. Ours are iterative.
  # (3,000 rather than 10,000 keys: sorted inserts into an unbalanced tree
  # are O(n^2) by design, and 3,000 is already far past the limit.)
  t <- BinarySearchTree$new()
  for (x in 1:3000) t$insert(x)
  expect_equal(t$height(), 3000)
  expect_equal(t$inorder(), as.numeric(1:3000))
  expect_equal(t$preorder(), as.numeric(1:3000))
  expect_true(t$remove(1))
  expect_equal(t$min(), 2)
})

test_that("linked list pop_back to empty then push_back keeps the tail consistent", {
  # Bug: tail still points at the removed node, so the next push_back is lost.
  lst <- LinkedList$new()
  lst$push_back(1); lst$push_back(2)
  lst$pop_back(); lst$pop_back()
  lst$push_back(3)
  expect_equal(lst$to_list(), list(3))
  expect_equal(lst$pop_front(), 3)
  expect_equal(lst$size(), 0)
})

test_that("dynamic array stores NULL without deleting a slot", {
  # Bug (R-specific): `x[[i]] <- NULL` removes element i from a list.
  arr <- DynamicArray$new()
  arr$push(1); arr$push(2)
  arr$set(0, NULL)
  expect_equal(arr$size(), 2)
  expect_null(arr$get(0))
  expect_equal(arr$get(1), 2)
})
