# Unit tests: Visitor (shopping cart).
#
# Author: Animesh Kumar Dubey

# Records which method each item called: proves the double dispatch.
Recorder <- R6::R6Class("Recorder", inherit = CartVisitor, public = list(
  calls = character(0),
  visit_book = function(book) self$calls <- c(self$calls, paste0("book:", book$name)),
  visit_electronics = function(item) self$calls <- c(self$calls, paste0("electronics:", item$name)),
  visit_food = function(item) self$calls <- c(self$calls, paste0("food:", item$name))
))

make_cart <- function(...) {
  cart <- ShoppingCart$new()
  for (it in list(...)) cart$add(do.call(create_item, it))
  cart
}

test_that("accept calls the method for the item's own kind, in cart order", {
  cart <- make_cart(list("food", "Tea", 300, 100), list("book", "Dune", 1999, 400),
                    list("electronics", "Cable", 250, 50))
  rec <- Recorder$new()
  cart$accept(rec)
  expect_equal(rec$calls, c("food:Tea", "book:Dune", "electronics:Cable"))
})

test_that("tax rates per kind and total", {
  cart <- make_cart(list("book", "Dune", 1999, 400), list("electronics", "Headphones", 4999, 250),
                    list("food", "Coffee", 1250, 1000))
  tax <- TaxVisitor$new()
  cart$accept(tax)
  expect_equal(tax$per_item_cents(), c(0, 900, 63))
  expect_equal(tax$total_cents(), 963)
})

test_that("tax rounds half up, not with R's banker's round()", {
  cart <- make_cart(list("food", "Gum", 10, 1), list("electronics", "Fuse", 25, 1),
                    list("electronics", "Pin", 2, 1))
  tax <- TaxVisitor$new()
  cart$accept(tax)
  expect_equal(tax$per_item_cents(), c(1, 5, 0)) # 0.5 -> 1, 4.5 -> 5, 0.36 -> 0
})

test_that("shipping weight boundaries", {
  cart <- make_cart(list("book", "a", 1, 500), list("book", "b", 1, 501), list("electronics", "c", 1, 0),
                    list("electronics", "d", 1, 1000), list("electronics", "e", 1, 1001),
                    list("food", "f", 1, 600), list("food", "g", 1, 601))
  ship <- ShippingVisitor$new()
  cart$accept(ship)
  expect_equal(ship$per_item_cents(), c(199, 399, 499, 599, 699, 150, 175))
  expect_equal(ship$total_cents(), 2720)
})

test_that("WeightVisitor is a new operation; no item class changed", {
  w <- WeightVisitor$new()
  make_cart(list("book", "a", 1, 400), list("food", "b", 1, 250))$accept(w)
  expect_equal(w$total_grams(), 650)
})

test_that("an empty cart gives zero totals", {
  cart <- ShoppingCart$new()
  tax <- TaxVisitor$new(); ship <- ShippingVisitor$new(); w <- WeightVisitor$new()
  cart$accept(tax); cart$accept(ship); cart$accept(w)
  expect_equal(c(tax$total_cents(), ship$total_cents(), w$total_grams()), c(0, 0, 0))
  expect_length(tax$per_item_cents(), 0)
})

test_that("items() keeps insertion order and add() chains", {
  cart <- ShoppingCart$new()$add(Food$new("x", 1, 1))$add(Book$new("y", 2, 2))
  expect_equal(vapply(cart$items(), function(i) i$name, ""), c("x", "y"))
})

test_that("each visitor starts with its own empty result", {
  a <- TaxVisitor$new()
  make_cart(list("food", "x", 100, 1))$accept(a)
  expect_length(TaxVisitor$new()$per_item_cents(), 0)
})

test_that("items are validated and read-only", {
  expect_error(Book$new("", 1, 1), class = "invalid_item_error")
  expect_error(Food$new("x", -1, 1), class = "invalid_item_error")
  expect_error(Electronics$new("x", 1, -1), class = "invalid_item_error")
  expect_error(Food$new("x", 1.5, 1), class = "invalid_item_error")
  expect_error(create_item("toy", "Ball", 1, 1), class = "invalid_item_error")
  expect_error(ShoppingCart$new()$add("not an item"), class = "invalid_item_error")
  item <- Food$new("Sample", 0, 0) # zero is valid
  expect_error(item$price_cents <- 5, "read-only")
})

test_that("create_item builds the right class", {
  expect_s3_class(create_item("book", "n", 1, 1), "Book")
  expect_s3_class(create_item("electronics", "n", 1, 1), "Electronics")
  expect_s3_class(create_item("food", "n", 1, 1), "Food")
})
