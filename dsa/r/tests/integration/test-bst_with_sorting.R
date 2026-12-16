# Integration 2 and 6: the BST, merge sort and remove_duplicates must agree.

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

test_that("remove_duplicates(merge_sort(xs)) equals BST in-order of xs", {
  set.seed(12)
  for (trial in 1:15) {
    xs <- sample(-30:30, sample(0:50, 1), replace = TRUE)
    tree <- BinarySearchTree$new()
    for (x in xs) tree$insert(x)
    expect_equal(remove_duplicates(merge_sort(xs)), tree$inorder())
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
