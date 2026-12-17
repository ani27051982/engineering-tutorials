# Unit tests: datastructures/balancedtree (RedBlackTree, CLRS)
#
# Author: Animesh Kumar Dubey

test_that("an empty red-black tree", {
  t <- RedBlackTree$new()
  expect_equal(t$size(), 0)
  expect_equal(t$height(), 0)
  expect_equal(t$black_height(), 0)
  expect_equal(t$inorder(), numeric(0))
  expect_equal(t$preorder_colors(), list())
  expect_true(t$validate())
  expect_false(t$remove(3))
  expect_error(t$min(), class = "tutorial_empty_error")
  expect_error(t$max(), class = "tutorial_empty_error")
})

test_that("the root is black and new nodes are red", {
  t <- RedBlackTree$new()
  t$insert(10)
  expect_equal(t$preorder_colors(), list(list(10, "B")))
  expect_equal(t$black_height(), 1)
  t$insert(5); t$insert(15)
  expect_equal(t$preorder_colors(), list(list(10, "B"), list(5, "R"), list(15, "R")))
})

test_that("insert fix-up: recolouring (case 1) and rotations (cases 2 and 3)", {
  t <- RedBlackTree$new()
  for (x in c(10, 5, 15, 1)) t$insert(x)       # red uncle 15: recolour
  expect_equal(t$preorder_colors(), list(list(10, "B"), list(5, "B"), list(1, "R"), list(15, "B")))
  u <- RedBlackTree$new()
  for (x in c(10, 5, 7)) u$insert(x)           # inner child: rotate twice
  expect_equal(u$preorder_colors(), list(list(7, "B"), list(5, "R"), list(10, "R")))
})

test_that("duplicates are rejected and keys must be numbers", {
  t <- RedBlackTree$new()
  expect_true(t$insert(1))
  expect_false(t$insert(1))
  expect_error(t$insert("x"), class = "tutorial_value_error")
  expect_equal(t$size(), 1)
})

test_that("sorted inserts keep the height within 2 log2(n + 1)", {
  t <- RedBlackTree$new()
  for (x in 1:1000) t$insert(x)
  expect_true(t$validate())
  expect_lte(t$height(), 2 * log2(1001))
  expect_equal(t$inorder(), as.numeric(1:1000))
  expect_equal(c(t$min(), t$max()), c(1, 1000))
})

test_that("seeded random inserts and removes keep every invariant", {
  set.seed(8)
  t <- RedBlackTree$new()
  present <- numeric(0)
  for (step in 1:600) {
    x <- sample(0:150, 1)
    if (runif(1) < 0.55) {
      expect_equal(t$insert(x), !(x %in% present))
      present <- union(present, x)
    } else {
      expect_equal(t$remove(x), x %in% present)
      present <- setdiff(present, x)
    }
    if (step %% 40 == 0) {
      expect_true(t$validate())
      expect_equal(t$inorder(), sort(present))
      expect_equal(t$size(), length(present))
      expect_lte(t$height(), 2 * log2(length(present) + 1))
    }
  }
  for (x in present) expect_true(t$remove(x))   # remove everything
  expect_equal(t$size(), 0)
  expect_true(t$validate())
})
