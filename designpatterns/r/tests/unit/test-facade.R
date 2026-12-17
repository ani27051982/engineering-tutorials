# Unit tests: Facade (OrderFacade over inventory, payment, shipping).
#
# Author: Animesh Kumar Dubey

#' Fresh subsystems and a facade over them.
make_world <- function(stock = list(BOOK = 5), declined = character(), online = TRUE) {
  inv <- Inventory$new(stock)
  pay <- PaymentGateway$new(declined)
  ship <- ShippingService$new(online)
  list(inv = inv, pay = pay, ship = ship, facade = OrderFacade$new(inv, pay, ship))
}

test_that("happy path places the order across all subsystems", {
  w <- make_world()
  res <- w$facade$place_order("alice", "BOOK", 2, 1500, "1 Main St")
  expect_equal(res$status, "PLACED")
  expect_equal(res$order_id, "ord-1")
  expect_equal(w$inv$available("BOOK"), 3L)
  expect_equal(w$pay$payment(res$payment_id)$amount_cents, 3000)
  expect_equal(w$ship$shipment_count(), 1)
})

test_that("out of stock is rejected and nothing is charged", {
  w <- make_world(stock = list(BOOK = 1))
  res <- w$facade$place_order("alice", "BOOK", 2, 1500, "addr")
  expect_equal(res$status, "REJECTED")
  expect_equal(res$reason, "out_of_stock")
  expect_null(w$pay$payment("pay-1"))
})

test_that("declined payment releases the reserved stock", {
  w <- make_world(declined = "bob")
  res <- w$facade$place_order("bob", "BOOK", 2, 1500, "addr")
  expect_equal(res$reason, "payment_declined")
  expect_equal(w$inv$available("BOOK"), 5L)
})

test_that("shipping failure refunds and releases", {
  w <- make_world(online = FALSE)
  res <- w$facade$place_order("alice", "BOOK", 1, 1500, "addr")
  expect_equal(res$reason, "shipping_failed")
  expect_true(w$pay$payment("pay-1")$refunded)
  expect_equal(w$inv$available("BOOK"), 5L)
})

test_that("invalid arguments are errors, not rejections", {
  w <- make_world()
  expect_error(w$facade$place_order("a", "BOOK", 0, 100, "x"), "qty")
  expect_error(w$facade$place_order("a", "BOOK", 1, -5, "x"), "unit_price_cents")
})

test_that("subsystems work on their own too", {
  inv <- Inventory$new(list(A = 1))
  expect_error(inv$reserve("A", 2), class = "out_of_stock_error")
  expect_equal(inv$available("unknown"), 0L)
  pay <- PaymentGateway$new()
  expect_error(pay$refund("nope"), "unknown payment")
})
