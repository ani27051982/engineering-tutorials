# Unit tests: datastructures/matrix (matrix_* functions)
#
# Author: Animesh Kumar Dubey

ds_m23 <- list(c(1, 2, 3), c(4, 5, 6))

test_that("inputs: list of rows or R matrix; [[]] and ragged rows are errors", {
  expect_equal(matrix_from_rows(ds_m23), matrix(1:6, 2, byrow = TRUE) + 0)
  expect_equal(dim(matrix_from_rows(list())), c(0L, 0L))
  expect_equal(matrix_from_rows(matrix(1:4, 2)), matrix(c(1, 2, 3, 4), 2))
  expect_error(matrix_from_rows(list(numeric(0))), class = "tutorial_value_error")
  expect_error(matrix_from_rows(list(c(1, 2), 3)), class = "tutorial_value_error")
  expect_error(matrix_from_rows(list(c("a"))), class = "tutorial_value_error")
  expect_error(matrix_from_rows(matrix(numeric(0), 1, 0)), class = "tutorial_value_error")
  expect_error(matrix_transpose("abc"), class = "tutorial_value_error")
  expect_equal(matrix_to_rows(matrix_from_rows(ds_m23)), ds_m23)
})

test_that("add checks shapes and agrees with +", {
  expect_equal(matrix_add(ds_m23, ds_m23), matrix_from_rows(ds_m23) * 2)
  expect_equal(dim(matrix_add(list(), list())), c(0L, 0L))
  expect_error(matrix_add(ds_m23, list(c(1, 2))), class = "tutorial_value_error")
})

test_that("multiply checks the inner dimensions and agrees with %*%", {
  b <- list(c(7, 8), c(9, 10), c(11, 12))
  expect_equal(matrix_to_rows(matrix_multiply(ds_m23, b)), list(c(58, 64), c(139, 154)))
  expect_equal(matrix_multiply(ds_m23, b), matrix_from_rows(ds_m23) %*% matrix_from_rows(b))
  expect_equal(dim(matrix_multiply(list(), list())), c(0L, 0L))
  expect_error(matrix_multiply(ds_m23, ds_m23), class = "tutorial_value_error")
  set.seed(6)
  for (trial in 1:10) {
    dims <- sample(1:5, 3, replace = TRUE)
    a <- matrix(sample(-5:5, dims[1] * dims[2], replace = TRUE), dims[1])
    b <- matrix(sample(-5:5, dims[2] * dims[3], replace = TRUE), dims[2])
    expect_equal(matrix_multiply(a, b), unname(a %*% b) + 0)
  }
})

test_that("transpose and rotate swap the dimensions of a rectangle", {
  expect_equal(matrix_transpose(ds_m23), t(matrix_from_rows(ds_m23)))
  rotated <- matrix_rotate_clockwise(ds_m23)
  expect_equal(dim(rotated), c(3L, 2L))
  expect_equal(matrix_to_rows(rotated), list(c(4, 1), c(5, 2), c(6, 3)))
  # Four quarter turns give the original back.
  sq <- matrix(1:9, 3)
  turned <- sq
  for (k in 1:4) turned <- matrix_rotate_clockwise(turned)
  expect_equal(turned, sq + 0)
  expect_equal(dim(matrix_rotate_clockwise(list())), c(0L, 0L))
})

test_that("spiral order walks a single remaining row or column once", {
  expect_equal(matrix_spiral_order(list(c(1, 2, 3), c(4, 5, 6), c(7, 8, 9))), c(1, 2, 3, 6, 9, 8, 7, 4, 5))
  expect_equal(matrix_spiral_order(list(1:4, 5:8, 9:12)), c(1, 2, 3, 4, 8, 12, 11, 10, 9, 5, 6, 7))
  expect_equal(matrix_spiral_order(list(c(1, 2, 3))), c(1, 2, 3))
  expect_equal(matrix_spiral_order(list(1, 2, 3)), c(1, 2, 3))
  expect_equal(matrix_spiral_order(list()), numeric(0))
  set.seed(1)
  for (trial in 1:10) {
    m <- matrix(seq_len(prod(dims <- sample(1:6, 2))), dims[1])
    expect_equal(sort(matrix_spiral_order(m)), as.numeric(seq_len(prod(dims))))   # each element once
  }
})

test_that("search_sorted finds every value with the staircase walk", {
  grid <- list(c(1, 4, 7, 11), c(2, 5, 8, 12), c(3, 6, 9, 16))
  m <- matrix_from_rows(grid)
  for (v in as.vector(m)) {
    pos <- matrix_search_sorted(grid, v)
    expect_equal(m[pos[1] + 1, pos[2] + 1], v)
  }
  expect_equal(matrix_search_sorted(grid, 10), c(-1, -1))
  expect_equal(matrix_search_sorted(grid, 0), c(-1, -1))
  expect_equal(matrix_search_sorted(list(), 1), c(-1, -1))
  expect_equal(matrix_search_sorted(list(c(1, 2, 2), c(2, 2, 3)), 2), c(0, 2))   # first met: top-right
  expect_error(matrix_search_sorted(grid, "a"), class = "tutorial_value_error")
})
