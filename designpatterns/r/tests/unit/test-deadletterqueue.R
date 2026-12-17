# Unit tests: Dead Letter Queue.
#
# Author: Animesh Kumar Dubey

poison_handler <- function(m) if (startsWith(m$body, "poison")) stop("cannot process ", m$body)

new_consumer <- function(max_attempts = 3, handler = poison_handler) {
  queue <- WorkQueue$new()
  dlq <- DeadLetterQueue$new()
  list(queue = queue, dlq = dlq, consumer = RetryingConsumer$new(queue, dlq, handler, max_attempts))
}

outcomes <- function(deliveries) vapply(deliveries, function(d) d$outcome, "")

test_that("a successful message is acked", {
  s <- new_consumer()
  s$queue$publish("m1", "hello")
  expect_equal(s$consumer$process_next(), list(message_id = "m1", outcome = "acked", attempt = 1L))
  expect_null(s$consumer$process_next())
  expect_equal(s$consumer$acked(), "m1")
})

test_that("a poison message is retried, then dead-lettered with its reason", {
  s <- new_consumer()
  s$queue$publish("m1", "poison")
  expect_equal(outcomes(s$consumer$drain()), c("retried", "retried", "dead_lettered"))
  expect_equal(s$dlq$entries(),
               list(list(message_id = "m1", body = "poison", reason = "cannot process poison", attempts = 3L)))
  expect_equal(s$queue$depth(), 0)
})

test_that("a retry goes to the tail of the queue", {
  s <- new_consumer()
  s$queue$publish("bad", "poison")
  s$queue$publish("m2", "a")
  s$queue$publish("m3", "b")
  ids <- vapply(s$consumer$drain(), function(d) d$message_id, "")
  expect_equal(ids, c("bad", "m2", "m3", "bad", "bad"))
})

test_that("the handler sees the current attempt", {
  seen <- integer()
  s <- new_consumer(3, function(m) {
    seen <<- c(seen, m$attempts)
    if (m$attempts < 2) stop("not yet")
  })
  s$queue$publish("m1", "x")
  s$consumer$drain()
  expect_equal(seen, 1:2)
})

test_that("redrive returns messages with a fresh budget", {
  fixed <- FALSE
  s <- new_consumer(2, function(m) if (!fixed) poison_handler(m))
  s$queue$publish("m1", "poison-a")
  s$queue$publish("m2", "poison-b")
  s$consumer$drain()
  fixed <- TRUE
  expect_equal(s$dlq$redrive(s$queue), 2)
  expect_equal(c(s$dlq$size(), s$queue$depth()), c(0, 2))
  expect_equal(outcomes(s$consumer$drain()), c("acked", "acked"))
  expect_equal(s$dlq$redrive(s$queue), 0)
})

test_that("one attempt means no retry, and a duplicate publish is delivered twice", {
  s <- new_consumer(1)
  s$queue$publish("m1", "x")
  s$queue$publish("m1", "x")
  s$queue$publish("p", "poison")
  expect_equal(outcomes(s$consumer$drain()), c("acked", "acked", "dead_lettered"))
})

test_that("max_attempts must be a whole number >= 1", {
  for (bad in list(0, -1, 1.5)) {
    expect_error(RetryingConsumer$new(WorkQueue$new(), DeadLetterQueue$new(), poison_handler, bad),
                 class = "invalid_argument_error")
  }
})
