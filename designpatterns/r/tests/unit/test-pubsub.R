# Unit tests: Publish-Subscribe broker (fan-out, wildcards, poll/ack, redelivery).
#
# Author: Animesh Kumar Dubey

new_broker <- function(timeout = 1000) {
  clock <- new.env()
  clock$now <- 0
  list(clock = clock, broker = PubSubBroker$new(timeout, clock = function() clock$now))
}
ids_of <- function(messages) vapply(messages, function(m) m$id, character(1))

test_that("a wildcard matches exactly one segment", {
  expect_true(topic_matches("orders.*", "orders.created"))
  expect_true(topic_matches("*.created", "orders.created"))
  expect_true(topic_matches("orders.*.eu", "orders.created.eu"))
  expect_false(topic_matches("orders.*", "orders"))
  expect_false(topic_matches("orders.*", "orders.created.eu"))
  expect_false(topic_matches("orders.created", "orders.cancelled"))
})

test_that("every subscription gets its own copy", {
  s <- new_broker()
  s$broker$subscribe("billing", "orders.created")
  s$broker$subscribe("email", "orders.*")
  s$broker$subscribe("other", "users.*")
  id <- s$broker$publish("orders.created", "o-1")
  for (name in c("billing", "email")) {
    expect_equal(s$broker$poll(name, 10),
                 list(list(id = id, topic = "orders.created", payload = "o-1", attempt = 1L)))
  }
  expect_equal(s$broker$pending_count("other"), 0)
})

test_that("a message without subscribers is dropped", {
  s <- new_broker()
  expect_equal(s$broker$publish("orders.created", "lost"), "m1")
  s$broker$subscribe("late", "orders.*")
  expect_length(s$broker$poll("late", 10), 0)
})

test_that("in-flight messages are invisible until the timeout", {
  s <- new_broker()
  s$broker$subscribe("s", "a")
  s$broker$publish("a", "x")
  expect_length(s$broker$poll("s", 1), 1)
  s$clock$now <- 999
  expect_length(s$broker$poll("s", 1), 0)
  s$clock$now <- 1000
  expect_equal(s$broker$poll("s", 1)[[1]]$attempt, 2L)
})

test_that("a redelivered message comes before newer ones", {
  s <- new_broker(100)
  s$broker$subscribe("w", "jobs.*")
  for (t in c("jobs.a", "jobs.b", "jobs.c")) s$broker$publish(t, "p")
  expect_equal(ids_of(s$broker$poll("w", 2)), c("m1", "m2"))
  expect_equal(ids_of(s$broker$poll("w", 2)), "m3")
  s$clock$now <- 100
  expect_equal(ids_of(s$broker$poll("w", 5)), c("m1", "m2", "m3"))
})

test_that("ack removes only delivered messages", {
  s <- new_broker()
  s$broker$subscribe("s", "a")
  s$broker$publish("a", "x")
  expect_false(s$broker$ack("s", "m1")) # never delivered
  s$broker$poll("s", 1)
  expect_true(s$broker$ack("s", "m1"))
  expect_false(s$broker$ack("s", "m1")) # already acknowledged
  expect_false(s$broker$ack("s", "m9"))
  expect_equal(s$broker$pending_count("s"), 0)
})

test_that("bad names, limits and subscriptions are errors", {
  s <- new_broker()
  s$broker$subscribe("s", "a.b")
  expect_error(s$broker$subscribe("s", "c"), class = "duplicate_subscription_error")
  expect_error(s$broker$subscribe("t", "a.b*"), class = "invalid_topic_error")
  expect_error(s$broker$subscribe("t", "a..b"), class = "invalid_topic_error")
  expect_error(s$broker$subscribe("t", "a."), class = "invalid_topic_error")
  expect_error(s$broker$publish("a.*", "x"), class = "invalid_topic_error")
  expect_error(s$broker$publish("", "x"), class = "invalid_topic_error")
  expect_error(s$broker$poll("s", 0), class = "invalid_argument_error")
  expect_error(s$broker$poll("nobody", 1), class = "unknown_subscription_error")
  expect_error(s$broker$ack("nobody", "m1"), class = "unknown_subscription_error")
  expect_error(s$broker$pending_count("nobody"), class = "unknown_subscription_error")
  expect_error(PubSubBroker$new(0), class = "invalid_argument_error")
})

test_that("unsubscribe drops the queue", {
  s <- new_broker()
  s$broker$subscribe("s", "a")
  s$broker$publish("a", "x")
  expect_true(s$broker$unsubscribe("s"))
  expect_false(s$broker$unsubscribe("s"))
  expect_error(s$broker$pending_count("s"), class = "unknown_subscription_error")
})
