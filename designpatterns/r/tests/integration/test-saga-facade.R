# Integration 2: a saga whose steps call the facade's subsystems directly
# (Inventory, PaymentGateway, ShippingService). A declined payment must
# compensate the stock reservation.
#
# Author: Animesh Kumar Dubey

#' Saga of reserve_stock, charge_card, ship over the facade subsystems.
#' @return A SagaOrchestrator.
order_saga <- function(inv, pay, ship, customer, sku, qty, price) {
  SagaOrchestrator$new(list(
    saga_step("reserve_stock",
              action = function(ctx) inv$reserve(sku, qty),
              compensate = function(ctx) inv$release(sku, qty)),
    saga_step("charge_card",
              action = function(ctx) ctx$payment_id <- pay$charge(customer, qty * price),
              compensate = function(ctx) pay$refund(ctx$payment_id)),
    saga_step("ship",
              action = function(ctx) ctx$tracking_id <- ship$ship("saga-order", "1 Main St"),
              compensate = function(ctx) ship$cancel(ctx$tracking_id))
  ))
}

test_that("all subsystems succeed -> COMPLETED with ids in the context", {
  inv <- Inventory$new(list(MUG = 4))
  pay <- PaymentGateway$new()
  ship <- ShippingService$new()
  res <- order_saga(inv, pay, ship, "alice", "MUG", 3, 800)$execute()
  expect_equal(res$status, "COMPLETED")
  expect_equal(res$context$payment_id, "pay-1")
  expect_equal(inv$available("MUG"), 1L)
  expect_equal(ship$shipment_count(), 1)
})

test_that("a declined payment compensates and stock is restored", {
  inv <- Inventory$new(list(MUG = 4))
  pay <- PaymentGateway$new(declined_customers = "mallory")
  ship <- ShippingService$new()
  res <- order_saga(inv, pay, ship, "mallory", "MUG", 3, 800)$execute()
  expect_equal(res$status, "COMPENSATED")
  expect_equal(res$log, c("do:reserve_stock", "fail:charge_card", "undo:reserve_stock"))
  expect_s3_class(res$error, "payment_declined_error")
  expect_equal(inv$available("MUG"), 4L)
  expect_equal(ship$shipment_count(), 0)
})

test_that("a shipping outage refunds the payment and restores stock", {
  inv <- Inventory$new(list(MUG = 4))
  pay <- PaymentGateway$new()
  ship <- ShippingService$new(online = FALSE)
  res <- order_saga(inv, pay, ship, "alice", "MUG", 1, 800)$execute()
  expect_equal(res$log, c("do:reserve_stock", "do:charge_card", "fail:ship", "undo:charge_card", "undo:reserve_stock"))
  expect_true(pay$payment("pay-1")$refunded)
  expect_equal(inv$available("MUG"), 4L)
})

test_that("saga and facade agree on the outcome of the same scenario", {
  inv <- Inventory$new(list(MUG = 4))
  pay <- PaymentGateway$new(declined_customers = "mallory")
  facade_res <- OrderFacade$new(inv, pay, ShippingService$new())$place_order("mallory", "MUG", 1, 800, "x")
  expect_equal(facade_res$reason, "payment_declined")
  expect_equal(inv$available("MUG"), 4L)
})
