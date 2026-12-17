# Unit tests: Flyweight (a forest sharing tree types).
#
# Author: Animesh Kumar Dubey

test_that("the factory returns the same object for the same fields", {
  f <- TreeFactory$new()
  a <- f$get_tree_type("Oak", "green", "rough")
  b <- f$get_tree_type("Oak", "green", "rough")
  c <- f$get_tree_type("Oak", "green", "smooth")
  expect_true(identical(a, b))
  expect_false(identical(a, c))
  expect_equal(f$type_count(), 2)
  expect_equal(c(a$name(), a$color(), a$texture()), c("Oak", "green", "rough"))
  expect_equal(a$intrinsic_bytes(), 13)
})

test_that("fields are never run together into one key", {
  f <- TreeFactory$new()
  expect_false(identical(f$get_tree_type("ab", "c", "d"), f$get_tree_type("a", "bc", "d")))
  expect_equal(f$type_count(), 2)
})

test_that("blank fields are rejected before anything is created", {
  forest <- Forest$new()
  expect_error(forest$plant_tree(0, 0, "", "green", "rough"), class = "blank_field_error")
  expect_error(forest$plant_tree(0, 0, "Oak", "  ", "rough"), class = "blank_field_error")
  expect_error(forest$plant_tree(0, 0, "Oak", "green", NA_character_), class = "blank_field_error")
  expect_equal(c(forest$tree_count(), forest$type_count()), c(0, 0))
})

test_that("trees keep only position and a reference", {
  forest <- Forest$new()
  a <- forest$plant_tree(1, 2, "Oak", "green", "rough")
  b <- forest$plant_tree(-3, 0, "Oak", "green", "rough")
  expect_true(identical(a$type(), b$type()))
  expect_equal(c(a$x(), b$y()), c(1, 0))
  expect_equal(forest$draw(), c("Oak [green, rough] at (1, 2)", "Oak [green, rough] at (-3, 0)"))
})

test_that("the memory estimate pays off only through sharing", {
  forest <- Forest$new()
  forest$plant_tree(0, 0, "Oak", "green", "rough")
  expect_equal(forest$memory_estimate(), list(with_flyweight = 37, without_flyweight = 29, saved = -8))
  for (i in 1:4) forest$plant_tree(i, i, "Oak", "green", "rough")
  expect_equal(forest$memory_estimate(), list(with_flyweight = 133, without_flyweight = 145, saved = 12))
})

test_that("forests can share one factory", {
  factory <- TreeFactory$new()
  north <- Forest$new(factory)
  south <- Forest$new(factory)
  a <- north$plant_tree(0, 0, "Pine", "green", "needles")
  b <- south$plant_tree(5, 5, "Pine", "green", "needles")
  expect_true(identical(a$type(), b$type()))
  expect_equal(north$type_count(), 1)
  expect_true(identical(south$factory(), factory))
})

test_that("two factories never share a cache", {
  f1 <- TreeFactory$new()
  f2 <- TreeFactory$new()
  f1$get_tree_type("Oak", "green", "rough")
  expect_equal(f2$type_count(), 0)
})
