# Integration 3: outbox relay -> observer EventBus -> idempotent consumer.
# Each event must be processed exactly once even when the relay runs twice
# or a publish failed (or "succeeded but the ack was lost") once.
#
# Author: Animesh Kumar Dubey

#' Store + bus + idempotent consumer subscribed to "order.created".
#' @return list(store, bus, consumer, processed)
wire <- function() {
  store <- OutboxStore$new()
  bus <- EventBus$new()
  processed <- character()
  consumer <- IdempotentConsumer$new(function(event) processed <<- c(processed, event$payload$order_id))
  bus$subscribe("shipping", "order.created", function(event, topic) consumer$handle(event))
  list(store = store, bus = bus, consumer = consumer, processed = function() processed)
}

test_that("events flow from the outbox to the consumer in order", {
  w <- wire()
  w$store$save_order_with_event("o1", list(total = 100))
  w$store$save_order_with_event("o2", list(total = 200))
  relay <- OutboxRelay$new(w$store, function(e) w$bus$publish(e$topic, e))
  expect_equal(relay$run_once()$published, 2L)
  expect_equal(w$processed(), c("o1", "o2"))
})

test_that("running the relay twice delivers nothing new", {
  w <- wire()
  w$store$save_order_with_event("o1", list())
  relay <- OutboxRelay$new(w$store, function(e) w$bus$publish(e$topic, e))
  relay$run_once()
  relay$run_once()
  expect_equal(w$processed(), "o1")
})

test_that("a failed publish is retried on the next run and processed once", {
  w <- wire()
  w$store$save_order_with_event("o1", list())
  w$store$save_order_with_event("o2", list())
  failures_left <- 1
  publish <- function(e) {
    if (e$id == "evt-2" && failures_left > 0) {
      failures_left <<- failures_left - 1
      stop("broker unavailable")
    }
    w$bus$publish(e$topic, e)
  }
  relay <- OutboxRelay$new(w$store, publish)
  first <- relay$run_once()
  expect_true(first$failed)
  expect_equal(first$published, 1L)
  expect_equal(vapply(w$store$pending_events(), function(e) e$id, ""), "evt-2")
  relay$run_once()
  expect_equal(w$processed(), c("o1", "o2"))
})

test_that("delivered-but-unacknowledged events are de-duplicated by the consumer", {
  w <- wire()
  w$store$save_order_with_event("o1", list())
  lose_ack <- TRUE
  publish <- function(e) {
    w$bus$publish(e$topic, e) # delivered...
    if (lose_ack) {
      lose_ack <<- FALSE
      stop("ack lost") # ...but the relay thinks it failed
    }
  }
  relay <- OutboxRelay$new(w$store, publish)
  relay$run_once()
  relay$run_once() # redelivers evt-1
  expect_equal(w$processed(), "o1")
  expect_equal(w$consumer$duplicate_count(), 1L)
  expect_length(w$store$pending_events(), 0)
})

test_that("a rolled-back transaction never reaches the bus", {
  w <- wire()
  w$store$fail_next_write("outbox")
  expect_error(w$store$save_order_with_event("o1", list()))
  OutboxRelay$new(w$store, function(e) w$bus$publish(e$topic, e))$run_once()
  expect_length(w$processed(), 0)
})
