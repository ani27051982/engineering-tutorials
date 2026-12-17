# Unit tests: Observer (EventBus).
#
# Author: Animesh Kumar Dubey

#' Collects "name:message" lines. handler(name) force()s its argument so
#' each handler keeps its own name even when built in a loop.
recorder <- function() {
  log <- character()
  list(
    handler = function(name) {
      force(name)
      function(message, topic) log <<- c(log, paste0(name, ":", message))
    },
    log = function() log
  )
}

test_that("delivery follows subscription order", {
  bus <- EventBus$new()
  r <- recorder()
  bus$subscribe("billing", "order.created", r$handler("billing"))
  bus$subscribe("email", "order.created", r$handler("email"))
  delivered <- bus$publish("order.created", "o1")
  expect_equal(r$log(), c("billing:o1", "email:o1"))
  expect_equal(delivered, c("billing", "email"))
})

test_that("duplicate subscribe is ignored and reported", {
  bus <- EventBus$new()
  expect_true(bus$subscribe("a", "t"))
  expect_false(bus$subscribe("a", "t"))
  expect_equal(bus$subscribers("t"), "a")
})

test_that("unsubscribe stops delivery; unknown unsubscribe is a no-op", {
  bus <- EventBus$new()
  r <- recorder()
  bus$subscribe("a", "t", r$handler("a"))
  expect_true(bus$unsubscribe("a", "t"))
  expect_false(bus$unsubscribe("ghost", "t"))
  bus$publish("t", "m")
  expect_length(r$log(), 0)
})

test_that("topics are isolated and publishing to an empty topic is fine", {
  bus <- EventBus$new()
  r <- recorder()
  bus$subscribe("a", "x", r$handler("a"))
  expect_equal(bus$publish("y", "m"), character())
  expect_length(r$log(), 0)
})

test_that("handlers receive the message object and the topic", {
  bus <- EventBus$new()
  got <- NULL
  bus$subscribe("s", "evt", function(message, topic) got <<- list(message, topic))
  bus$publish("evt", list(id = 7))
  expect_equal(got, list(list(id = 7), "evt"))
})

test_that("a failing handler propagates to the publisher", {
  bus <- EventBus$new()
  bus$subscribe("bad", "t", function(message, topic) stop("boom"))
  expect_error(bus$publish("t", "m"), "boom")
  expect_error(bus$subscribe("x", "t", handler = "not a function"), "function")
})
