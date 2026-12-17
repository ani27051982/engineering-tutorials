# Integration: transactional outbox -> work queue with DLQ -> idempotent consumer.
#
# The outbox relay publishes "order.created" events to a work queue. A lost
# acknowledgement makes the relay publish an event twice; the idempotent
# consumer charges it once. An order from a blocked customer cannot be billed:
# it is retried, then parked in the dead letter queue while the other orders
# keep flowing.
#
# Author: Animesh Kumar Dubey

test_that("outbox duplicates are charged once and poison goes to the DLQ", {
  store <- OutboxStore$new()
  store$save_order_with_event("o1", list(customer = "ann", amount_cents = 500))
  store$save_order_with_event("o2", list(customer = "mallory", amount_cents = 900))
  store$save_order_with_event("o3", list(customer = "ann", amount_cents = 250))

  blocked <- "mallory"
  charge <- function(message, tx) {
    parts <- strsplit(message$body, ":", fixed = TRUE)[[1]]
    if (parts[[1]] %in% blocked) stop(sprintf("customer %s is blocked", parts[[1]]))
    tx$put(parts[[1]], tx$get(parts[[1]]) + as.numeric(parts[[2]]))
  }
  queue <- WorkQueue$new()
  dlq <- DeadLetterQueue$new()
  billing <- IdempotentMessageConsumer$new(charge, function() 0, 60000)
  consumer <- RetryingConsumer$new(queue, dlq, function(m) billing$handle(Message(m$message_id, m$body)),
                                   max_attempts = 3)

  # The first publish reaches the queue but its acknowledgement is lost, so
  # the relay leaves evt-1 pending and publishes it again on the next run.
  ack_lost <- TRUE
  relay <- OutboxRelay$new(store, function(event) {
    queue$publish(event$id, sprintf("%s:%s", event$payload$customer, event$payload$amount_cents))
    if (ack_lost) {
      ack_lost <<- FALSE
      stop("ack lost")
    }
  })
  first <- relay$run_once()
  expect_true(first$failed)
  expect_equal(first$published, 0)
  expect_equal(relay$run_once()$published, 3) # evt-1 again
  expect_equal(queue$depth(), 4)

  deliveries <- consumer$drain()
  expect_equal(billing$value("ann"), 750)
  expect_equal(billing$duplicates(), 1)
  acked <- Filter(function(d) d$outcome == "acked", deliveries)
  expect_equal(vapply(acked, function(d) d$message_id, ""), c("evt-1", "evt-1", "evt-3"))
  dead <- dlq$entries()
  expect_length(dead, 1)
  expect_equal(dead[[1]][c("message_id", "attempts", "reason")],
               list(message_id = "evt-2", attempts = 3L, reason = "customer mallory is blocked"))
  expect_length(store$pending_events(), 0)
})
