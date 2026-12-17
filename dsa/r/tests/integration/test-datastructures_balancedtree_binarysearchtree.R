# Integration (DS): AVL, red-black and the unbalanced BST hold the same keys,
# so their in-order traversals agree after any sequence of inserts and
# removes; only the shapes (and heights) differ.
#
# Author: Animesh Kumar Dubey

test_that("AVL and red-black in-order equal the BST in-order on seeded random edits", {
  set.seed(301)
  for (trial in 1:8) {
    bst <- BinarySearchTree$new()
    avl <- AvlTree$new()
    rb <- RedBlackTree$new()
    for (step in 1:300) {
      x <- sample(0:120, 1)
      if (runif(1) < 0.6) {
        added <- bst$insert(x)
        expect_equal(avl$insert(x), added)
        expect_equal(rb$insert(x), added)
      } else {
        removed <- bst$remove(x)
        expect_equal(avl$remove(x), removed)
        expect_equal(rb$remove(x), removed)
      }
    }
    expect_equal(avl$inorder(), bst$inorder())
    expect_equal(rb$inorder(), bst$inorder())
    expect_equal(avl$size(), bst$size())
    expect_equal(rb$size(), bst$size())
    expect_true(avl$validate())
    expect_true(rb$validate())
    if (bst$size() > 0) {
      expect_equal(c(avl$min(), avl$max()), c(bst$min(), bst$max()))
      expect_equal(c(rb$min(), rb$max()), c(bst$min(), bst$max()))
    }
  }
})

test_that("on sorted input the balanced trees stay short while the BST becomes a chain", {
  bst <- BinarySearchTree$new(); avl <- AvlTree$new(); rb <- RedBlackTree$new()
  for (x in 1:300) { bst$insert(x); avl$insert(x); rb$insert(x) }
  expect_equal(bst$height(), 300)
  expect_lt(avl$height(), 1.4405 * log2(302))
  expect_lte(rb$height(), 2 * log2(301))
  expect_equal(avl$inorder(), bst$inorder())
  expect_equal(rb$inorder(), bst$inorder())
})
