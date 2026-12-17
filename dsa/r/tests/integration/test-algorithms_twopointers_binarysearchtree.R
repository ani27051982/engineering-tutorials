# Integration 6: remove_duplicates(merge_sort(xs)) equals the BST in-order of xs.
#
# Author: Animesh Kumar Dubey

test_that("remove_duplicates(merge_sort(xs)) equals BST in-order of xs", {
  set.seed(12)
  for (trial in 1:15) {
    xs <- sample(-30:30, sample(0:50, 1), replace = TRUE)
    tree <- BinarySearchTree$new()
    for (x in xs) tree$insert(x)
    expect_equal(remove_duplicates(merge_sort(xs)), tree$inorder())
  }
})
