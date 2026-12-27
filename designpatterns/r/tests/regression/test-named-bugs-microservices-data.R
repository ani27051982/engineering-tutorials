# Named regressions for the microservices data patterns: each test guards a
# bug that is easy to reintroduce. The test name says which bug.
#
# Author: Animesh Kumar Dubey

# -- databaseperservice --------------------------------------------------------

test_that("bug: shared-table credit check ignores existing reservations", {
  # With a shared database both 60.00 orders pass "amount <= limit" and the
  # customer ends up over-committed; through the customer service's API the
  # second order is refused.
  db <- SharedDatabase$new()
  db$customers[["c1"]] <- list(credit_limit_cents = 10000, reserved_cents = 0)
  shared <- SharedDatabaseOrderService$new(db)
  shared$place_order("o1", "c1", 6000)
  shared$place_order("o2", "c1", 6000)
  expect_true(db$over_committed("c1"))

  customers <- CustomerService$new()
  customers$register_customer("c1", 10000)
  orders <- OrderService$new(customers)
  orders$place_order("o1", "c1", 6000)
  expect_error(orders$place_order("o2", "c1", 6000), class = "credit_limit_exceeded_error")
  expect_equal(customers$available_credit("c1"), 4000)
})

test_that("bug: a rejected credit reservation must not leave an order behind", {
  customers <- CustomerService$new()
  customers$register_customer("c1", 100)
  orders <- OrderService$new(customers)
  expect_error(orders$place_order("o1", "c1", 101), class = "credit_limit_exceeded_error")
  expect_null(orders$get_order("o1"))
})

test_that("bug: releasing credit twice must not free it twice", {
  # A retried release (e.g. after a timeout) must not give extra credit.
  customers <- CustomerService$new()
  customers$register_customer("c1", 1000)
  customers$reserve_credit("c1", "o1", 400)
  customers$reserve_credit("c1", "o2", 600)
  expect_true(customers$release_credit("c1", "o1"))
  expect_false(customers$release_credit("c1", "o1"))
  expect_equal(customers$available_credit("c1"), 400)
})

# -- cqrs ----------------------------------------------------------------------

test_that("bug: projecting twice must not apply an event twice", {
  # A projector that replays from the start instead of from its checkpoint.
  write <- CatalogWriteModel$new()
  view <- ProductListView$new()
  projector <- CatalogProjector$new(write, view)
  write$create_product("p1", "Mug", "kitchen", 1200)
  write$adjust_stock("p1", 1)
  expect_equal(projector$project(), 2)
  expect_equal(projector$project(), 0)
  expect_equal(view$checkpoint(), 2)
  expect_length(view$list_category("kitchen"), 1)
})

test_that("bug: a rejected command must not record an event", {
  # Appending before validating would show a refused change on the read side.
  write <- CatalogWriteModel$new()
  write$create_product("p1", "Mug", "kitchen", 1200)
  expect_error(write$adjust_stock("p1", -1), class = "command_rejected_error")
  expect_equal(write$last_position(), 1)
})

test_that("bug: list_category must sort skus in plain string order, not the locale's", {
  # sort() collates by locale ("a10" vs "B2" differ between locales); the
  # contract asks for plain byte order everywhere.
  write <- CatalogWriteModel$new()
  view <- ProductListView$new()
  for (sku in c("b", "B", "a")) write$create_product(sku, "x", "k", 1)
  CatalogProjector$new(write, view)$project()
  expect_equal(vapply(view$list_category("k"), function(r) r$sku, ""), c("B", "a", "b"))
})

# -- eventsourcing -------------------------------------------------------------

test_that("bug: a stale writer cannot overdraw with an outdated balance", {
  # Appending without the expected version lets two withdrawals both pass.
  store <- EventStore$new()
  accounts <- AccountService$new(store)
  accounts$open_account("a1", "ann")
  accounts$deposit("a1", 1000)
  first <- accounts$load("a1")
  second <- accounts$load("a1") # two concurrent requests
  store$append("a1", first$version, first$withdraw(1000))
  err <- tryCatch(store$append("a1", second$version, second$withdraw(1000)), error = function(e) e)
  expect_s3_class(err, "concurrency_conflict_error")
  expect_equal(c(err$expected, err$actual), c(2, 3))
  expect_equal(accounts$balance("a1"), 0)
})

test_that("bug: a conflicting append must write none of its events", {
  store <- EventStore$new()
  store$append("s", 0, list(money_deposited(1)))
  expect_error(store$append("s", 0, list(money_deposited(2), money_withdrawn(1))),
               class = "concurrency_conflict_error")
  expect_equal(store$version("s"), 1)
  expect_length(store$read_all(), 1)
})

# -- idempotentconsumer --------------------------------------------------------

# A billing handler whose first call fails after writing.
flaky_billing <- function() {
  calls <- 0
  function(message, tx) {
    calls <<- calls + 1
    tx$put("acct", tx$get("acct") + as.numeric(message$body))
    if (calls == 1) stop("database timeout")
  }
}

test_that("bug: recording the id before the effect loses the effect when it fails", {
  buggy <- RecordFirstConsumer$new(flaky_billing())
  expect_error(buggy$handle(Message("m1", "500")), "database timeout")
  expect_false(buggy$handle(Message("m1", "500"))) # redelivery skipped...
  expect_equal(buggy$value("acct"), 0)              # ...so the 500 is never charged

  fixed <- IdempotentMessageConsumer$new(flaky_billing(), function() 0, 60000)
  expect_error(fixed$handle(Message("m1", "500")), "database timeout")
  expect_true(fixed$handle(Message("m1", "500")))
  expect_equal(fixed$value("acct"), 500)
})

test_that("bug: a failed handler's writes must not leak into state", {
  consumer <- IdempotentMessageConsumer$new(function(m, tx) {
    tx$put("a", 1)
    stop("second write failed")
  }, function() 0, 1000)
  expect_error(consumer$handle(Message("m1", "")), "second write failed")
  expect_equal(consumer$value("a"), 0)
  expect_equal(consumer$remembered(), 0)
})

# -- deadletterqueue -----------------------------------------------------------

test_that("bug: a poison message must not block the messages behind it", {
  # Retrying the head message in place stalls the whole queue.
  queue <- WorkQueue$new()
  dlq <- DeadLetterQueue$new()
  queue$publish("bad", "poison")
  queue$publish("good", "ok")
  consumer <- RetryingConsumer$new(queue, dlq, function(m) if (m$body == "poison") stop("unparseable"), 5)
  first <- consumer$process_next()
  second <- consumer$process_next()
  expect_equal(first$outcome, "retried")
  expect_equal(c(second$message_id, second$outcome), c("good", "acked"))
})

test_that("bug: redrive must reset the attempt count", {
  # Redriving with the old count makes the message die again on its first try.
  queue <- WorkQueue$new()
  dlq <- DeadLetterQueue$new()
  queue$publish("m1", "x")
  consumer <- RetryingConsumer$new(queue, dlq, function(m) stop("bug"), 2)
  consumer$drain()
  expect_equal(dlq$size(), 1)
  dlq$redrive(queue)
  delivery <- consumer$process_next()
  expect_equal(delivery$outcome, "retried")
  expect_equal(delivery$attempt, 1)
})

test_that("bug: categories() of a view that has no products yet failed instead of being empty", {
  # sort(NULL, method = "radix") is an error, and names() of an empty list is NULL.
  expect_equal(ProductListView$new()$categories(), character())
})

test_that("bug: saving an order id twice replaced the first order and announced it a second time", {
  store <- OutboxStore$new()
  store$save_order_with_event("o1", list(total = 500))
  expect_error(store$save_order_with_event("o1", list(total = 1)), class = "duplicate_order_error")
  expect_equal(store$get_order("o1"), list(total = 500))
  expect_length(store$all_events(), 1)
})
