# Unit tests: Decorator (coffee add-ons).
#
# Author: Animesh Kumar Dubey

test_that("base drinks have menu prices", {
  expect_equal(Espresso$new()$cost(), 200L)
  expect_equal(HouseBlend$new()$description(), "House Blend")
})

test_that("decorators stack cost and description", {
  drink <- Whip$new(Milk$new(Espresso$new()))
  expect_equal(drink$cost(), 320L)
  expect_equal(drink$description(), "Espresso, Milk, Whip")
})

test_that("the same add-on can be applied twice", {
  drink <- Sugar$new(Sugar$new(HouseBlend$new()))
  expect_equal(drink$cost(), 190L)
  expect_equal(drink$description(), "House Blend, Sugar, Sugar")
})

test_that("a decorated drink is still a Beverage", {
  expect_s3_class(Milk$new(Espresso$new()), "Beverage")
  expect_error(Milk$new("espresso"), "Beverage")
})

test_that("order_coffee builds from menu keys and keeps add-on order", {
  drink <- order_coffee("house_blend", c("sugar", "milk"))
  expect_equal(drink$cost(), 220L)
  expect_equal(drink$description(), "House Blend, Sugar, Milk")
})

test_that("unknown menu items are errors", {
  expect_error(order_coffee("latte"), class = "unknown_menu_item_error")
  expect_error(order_coffee("espresso", "caramel"), class = "unknown_menu_item_error")
})
