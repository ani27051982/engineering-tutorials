# Unit tests: Database per Service.
#
# Author: Animesh Kumar Dubey

new_services <- function(limit = 10000) {
  customers <- CustomerService$new()
  customers$register_customer("c1", limit)
  list(customers = customers, orders = OrderService$new(customers))
}

test_that("placing an order reserves credit through the customer service", {
  s <- new_services()
  order <- s$orders$place_order("o1", "c1", 6000)
  expect_equal(order, list(order_id = "o1", customer_id = "c1", amount_cents = 6000, status = "PLACED"))
  expect_equal(s$customers$available_credit("c1"), 4000)
  expect_equal(s$orders$order_status("o1"), "PLACED")
})

test_that("reserving exactly the available credit succeeds, one cent more fails", {
  s <- new_services(1000)
  expect_error(s$orders$place_order("o1", "c1", 1001), class = "credit_limit_exceeded_error")
  s$orders$place_order("o2", "c1", 1000)
  expect_equal(s$customers$available_credit("c1"), 0)
})

test_that("credit errors carry the amounts", {
  s <- new_services(1000)
  err <- tryCatch(s$customers$reserve_credit("c1", "o1", 1500), error = function(e) e)
  expect_s3_class(err, "service_error")
  expect_equal(c(err$requested, err$available), c(1500, 1000))
})

test_that("unknown customers are rejected everywhere", {
  s <- new_services()
  expect_error(s$orders$place_order("o1", "ghost", 100), class = "unknown_customer_error")
  expect_error(s$customers$available_credit("ghost"), class = "unknown_customer_error")
  expect_error(s$customers$release_credit("ghost", "o1"), class = "unknown_customer_error")
  expect_null(s$orders$get_order("o1"))
})

test_that("invalid input is rejected before credit is touched", {
  s <- new_services()
  expect_error(s$orders$place_order("o1", "c1", 0), class = "invalid_argument_error")
  s$orders$place_order("o1", "c1", 100)
  expect_error(s$orders$place_order("o1", "c1", 100), class = "invalid_argument_error")
  expect_error(s$customers$reserve_credit("c1", "o1", 5), class = "invalid_argument_error")
  expect_error(s$customers$register_customer("c1", 5), class = "invalid_argument_error")
  expect_error(s$customers$register_customer("c2", -1), class = "invalid_argument_error")
  expect_equal(s$customers$available_credit("c1"), 9900)
})

test_that("a zero limit is allowed but holds no credit", {
  customers <- CustomerService$new()
  customers$register_customer("c0", 0)
  expect_equal(customers$available_credit("c0"), 0)
  expect_error(customers$reserve_credit("c0", "o1", 1), class = "credit_limit_exceeded_error")
})

test_that("cancelling releases credit once and only a PLACED order", {
  s <- new_services()
  s$orders$place_order("o1", "c1", 6000)
  s$orders$cancel_order("o1")
  expect_equal(s$orders$order_status("o1"), "CANCELLED")
  expect_equal(s$customers$available_credit("c1"), 10000)
  expect_error(s$orders$cancel_order("o1"), class = "invalid_state_error")
  expect_error(s$orders$cancel_order("o9"), class = "unknown_order_error")
  expect_error(s$orders$order_status("o9"), class = "unknown_order_error")
})

test_that("each service keeps its data private", {
  s <- new_services()
  expect_null(s$customers$customers)
  expect_null(s$orders$orders)
})

test_that("the shared-database anti-pattern over-commits a customer", {
  db <- SharedDatabase$new()
  db$customers[["c1"]] <- list(credit_limit_cents = 10000, reserved_cents = 0)
  service <- SharedDatabaseOrderService$new(db)
  service$place_order("o1", "c1", 6000)
  expect_false(db$over_committed("c1"))
  service$place_order("o2", "c1", 6000)
  expect_true(db$over_committed("c1"))
  expect_error(service$place_order("o3", "c1", 10001), class = "credit_limit_exceeded_error")
})
