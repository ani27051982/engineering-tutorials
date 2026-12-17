# Integration: Interpreter expressions as Strategy pricing rules and inside a
# new Visitor.
#
# 1. expression_pricing() turns a parsed rule over `unit` and `qty` into a
#    strategy of the strategy lesson (a function(unit_price_cents, quantity)),
#    so a rule written as text in a config file drops into price_line_item().
# 2. ExpressionShippingVisitor is a new cart operation (no item class
#    changes) whose per-kind rules are expressions over `price` and `weight`.
#
# Author: Animesh Kumar Dubey

#' A pricing strategy whose formula is an interpreted expression. The rule
#' is parsed once, when the strategy is built, so a bad rule fails at load
#' time and not at checkout.
expression_pricing <- function(rule) {
  tree <- parse_expression(rule)
  function(unit_price_cents, quantity) {
    check_price_inputs(unit_price_cents, quantity) # the strategy lesson's own check
    tree$evaluate(list(unit = unit_price_cents, qty = quantity))
  }
}

#' Shipping from per-kind expression rules; a new visitor, no item changes.
ExpressionShippingVisitor <- R6::R6Class("ExpressionShippingVisitor", inherit = CartVisitor,
  public = list(
    per_item = numeric(0),
    initialize = function(rules) private$rules <- lapply(rules, parse_expression),
    visit_book = function(book) private$charge("book", book),
    visit_electronics = function(item) private$charge("electronics", item),
    visit_food = function(item) private$charge("food", item)
  ),
  private = list(
    rules = NULL,
    charge = function(kind, item) {
      ctx <- list(price = item$price_cents, weight = item$weight_grams)
      self$per_item <- c(self$per_item, private$rules[[kind]]$evaluate(ctx))
    }
  )
)

test_that("an expression rule is a drop-in pricing strategy", {
  every_tenth_free <- expression_pricing("unit * qty - qty / 10 * unit")
  expect_equal(price_line_item(every_tenth_free, 1000, 25), 23000) # 25 units, 2 free
  expect_equal(price_line_item(every_tenth_free, 1000, 9), 9000)
  expect_equal(price_line_item(percentage_pricing(10), 1000, 25), 22500)
})

test_that("an expression matches the built-in bulk strategy above the threshold", {
  as_text <- expression_pricing("(unit - 100) * qty")
  for (qty in c(10, 11, 50)) {
    expect_equal(price_line_item(as_text, 1000, qty), price_line_item(bulk_pricing(10, 100), 1000, qty))
  }
})

test_that("a bad rule is rejected when it is loaded, not at checkout", {
  expect_error(expression_pricing("unit * * qty"), class = "expression_syntax_error")
  quantity_typo <- expression_pricing("unit * quantity") # parses; the variable is checked on use
  expect_error(quantity_typo(100, 1), class = "unknown_variable_error")
  expect_error(expression_pricing("unit")(100, -1), class = "invalid_price_error")
})

test_that("shipping rules as expressions in a new visitor", {
  cart <- ShoppingCart$new()$
    add(Book$new("Dune", 1999, 400))$
    add(Electronics$new("Headphones", 4999, 250))$
    add(Food$new("Coffee beans", 1250, 1000))
  promo <- ExpressionShippingVisitor$new(list(
    book = "199 + weight / 1000 * 100",
    electronics = "price / 100 + 300",
    food = "weight / 100 * 30"
  ))
  standard <- ShippingVisitor$new()
  cart$accept(promo)
  cart$accept(standard)
  expect_equal(promo$per_item, c(199, 349, 300))
  expect_equal(standard$per_item_cents(), c(199, 599, 250))
  expect_equal(sum(promo$per_item) - standard$total_cents(), -200)
})
