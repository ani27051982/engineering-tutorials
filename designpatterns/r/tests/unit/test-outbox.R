# Unit tests: Transactional Outbox.
#
# Author: Animesh Kumar Dubey

test_that("saving an order appends a pending event atomically", {
  store <- OutboxStore$new()
  id <- store$save_order_with_event("o1", list(total = 500))
  expect_equal(id, "evt-1")
  expect_equal(store$get_order("o1")$total, 500)
  pending <- store$pending_events()
  expect_length(pending, 1)
  expect_equal(pending[[1]]$payload$order_id, "o1")
})

test_that("a failing outbox write rolls back the order too", {
  store <- OutboxStore$new()
  store$fail_next_write("outbox")
  expect_error(store$save_order_with_event("o1", list(total = 1)), class = "store_write_error")
  expect_equal(store$order_count(), 0)
  expect_length(store$all_events(), 0)
  # the store keeps working and ids stay gap-free after the rollback
  expect_equal(store$save_order_with_event("o2", list(total = 2)), "evt-1")
})

test_that("a failing order write appends no event", {
  store <- OutboxStore$new()
  store$fail_next_write("orders")
  expect_error(store$save_order_with_event("o1", list()), class = "store_write_error")
  expect_length(store$pending_events(), 0)
})

test_that("relay publishes in order and marks events sent", {
  store <- OutboxStore$new()
  store$save_order_with_event("o1", list())
  store$save_order_with_event("o2", list())
  seen <- character()
  relay <- OutboxRelay$new(store, function(e) seen <<- c(seen, e$id))
  res <- relay$run_once()
  expect_equal(res$published, 2L)
  expect_equal(seen, c("evt-1", "evt-2"))
  expect_length(store$pending_events(), 0)
  expect_equal(relay$run_once()$published, 0L) # nothing left
})

test_that("publish failure leaves the event pending for the next run", {
  store <- OutboxStore$new()
  store$save_order_with_event("o1", list())
  broker_up <- FALSE
  relay <- OutboxRelay$new(store, function(e) if (!broker_up) stop("broker down"))
  res <- relay$run_once()
  expect_true(res$failed)
  expect_length(store$pending_events(), 1)
  broker_up <- TRUE
  expect_equal(relay$run_once()$published, 1L)
})

test_that("idempotent consumer processes each id once", {
  handled <- character()
  consumer <- IdempotentConsumer$new(function(e) handled <<- c(handled, e$id))
  expect_true(consumer$handle(list(id = "evt-1")))
  expect_false(consumer$handle(list(id = "evt-1")))
  expect_true(consumer$handle(list(id = "evt-2")))
  expect_equal(handled, c("evt-1", "evt-2"))
  expect_equal(consumer$duplicate_count(), 1L)
})

test_that("consumer failure does not mark the event processed", {
  attempts <- 0
  consumer <- IdempotentConsumer$new(function(e) {
    attempts <<- attempts + 1
    if (attempts == 1) stop("transient")
  })
  expect_error(consumer$handle(list(id = "evt-1")), "transient")
  expect_true(consumer$handle(list(id = "evt-1")))
  expect_equal(consumer$processed_ids(), "evt-1")
})
