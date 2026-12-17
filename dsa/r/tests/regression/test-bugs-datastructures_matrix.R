# Regression: named bugs in the matrix lesson (contract section 13).
#
# Author: Animesh Kumar Dubey

test_that("spiral_single_row_or_column_not_repeated", {
  # 3x4 ends on a single middle row, 4x3 on a single middle column: each
  # must be walked once, not there and back.
  expect_equal(matrix_spiral_order(list(1:4, 5:8, 9:12)), c(1, 2, 3, 4, 8, 12, 11, 10, 9, 5, 6, 7))
  expect_equal(matrix_spiral_order(list(1:3, 4:6, 7:9, 10:12)), c(1, 2, 3, 6, 9, 12, 11, 10, 7, 4, 5, 8))
})

test_that("rotate_clockwise_rectangular_swaps_dimensions", {
  out <- matrix_rotate_clockwise(list(c(1, 2, 3), c(4, 5, 6)))
  expect_equal(dim(out), c(3L, 2L))
  expect_equal(matrix_to_rows(out), list(c(4, 1), c(5, 2), c(6, 3)))
})

test_that("multiply_checks_inner_dimensions", {
  # 2x3 times 2x3: the outer dimensions match, the inner ones do not.
  a <- list(c(1, 2, 3), c(4, 5, 6))
  expect_error(matrix_multiply(a, a), class = "tutorial_value_error")
  expect_equal(dim(matrix_multiply(a, matrix_transpose(a))), c(2L, 2L))
})
