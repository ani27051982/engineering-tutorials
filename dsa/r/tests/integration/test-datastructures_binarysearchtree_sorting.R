# Integration 2: BST in-order traversal agrees with the sorting lessons.
#
# Author: Animesh Kumar Dubey

test_that("BST in-order equals merge_sort of the distinct inserted values", {
  set.seed(11)
  for (trial in 1:15) {
    xs <- sample(0:60, 40, replace = TRUE)
    tree <- BinarySearchTree$new()
    for (x in xs) tree$insert(x)
    expect_equal(tree$inorder(), merge_sort(unique(xs)))
    expect_equal(tree$size(), length(unique(xs)))
  }
})

test_that("in-order stays sorted while values are removed", {
  set.seed(13)
  xs <- sample(1:100, 50)
  tree <- BinarySearchTree$new()
  for (x in xs) tree$insert(x)
  remaining <- xs
  for (x in sample(xs, 25)) {
    expect_true(tree$remove(x))
    remaining <- setdiff(remaining, x)
    expect_equal(tree$inorder(), quick_sort(remaining))
  }
})
