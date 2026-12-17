# Unit tests: Idempotent Consumer.
#
# Author: Animesh Kumar Dubey

# Body "<account>:<amount>" adds the amount to the account.
credit <- function(message, tx) {
  parts <- strsplit(message$body, ":", fixed = TRUE)[[1]]
  tx$put(parts[[1]], tx$get(parts[[1]]) + as.numeric(parts[[2]]))
}

test_that("a duplicate delivery is skipped", {
  consumer <- IdempotentMessageConsumer$new(credit, function() 0, 1000)
  expect_true(consumer$handle(Message("m1", "a:500")))
  expect_false(consumer$handle(Message("m1", "a:500")))
  expect_equal(c(consumer$value("a"), consumer$duplicates(), consumer$remembered()), c(500, 1, 1))
})

test_that("a transaction reads its own writes and absent keys are 0", {
  consumer <- IdempotentMessageConsumer$new(function(m, tx) {
    tx$put("a", tx$get("a") + 1)
    tx$put("a", tx$get("a") + 1)
  }, function() 0, 1000)
  consumer$handle(Message("m1", ""))
  expect_equal(c(consumer$value("a"), consumer$value("missing")), c(2, 0))
})

test_that("a failure rolls back and does not record the id", {
  fail <- TRUE
  consumer <- IdempotentMessageConsumer$new(function(m, tx) {
    credit(m, tx)
    if (fail) {
      fail <<- FALSE
      stop("boom")
    }
  }, function() 0, 1000)
  expect_error(consumer$handle(Message("m1", "a:5")), "boom")
  expect_equal(c(consumer$value("a"), consumer$remembered()), c(0, 0))
  expect_true(consumer$handle(Message("m1", "a:5")))
  expect_equal(consumer$value("a"), 5)
})

test_that("ids expire exactly at the retention window", {
  now <- 0
  consumer <- IdempotentMessageConsumer$new(credit, function() now, 1000)
  consumer$handle(Message("m1", "a:1"))
  now <- 999
  expect_false(consumer$handle(Message("m1", "a:1")))
  now <- 1000
  expect_equal(consumer$remembered(), 0)
  expect_true(consumer$handle(Message("m1", "a:1")))
  expect_equal(consumer$value("a"), 2)
})

test_that("a duplicate does not refresh the remembered time", {
  now <- 0
  consumer <- IdempotentMessageConsumer$new(credit, function() now, 100)
  consumer$handle(Message("m1", "a:1"))
  now <- 50
  consumer$handle(Message("m2", "a:1"))
  consumer$handle(Message("m1", "a:1")) # duplicate
  now <- 100
  expect_equal(consumer$remembered(), 1)
})

test_that("retention must be positive", {
  expect_error(IdempotentMessageConsumer$new(credit, function() 0, 0), class = "invalid_argument_error")
  expect_error(IdempotentMessageConsumer$new(credit, function() 0, -1), class = "invalid_argument_error")
})

test_that("the record-first consumer loses the effect", {
  fail <- TRUE
  consumer <- RecordFirstConsumer$new(function(m, tx) {
    if (fail) {
      fail <<- FALSE
      stop("boom")
    }
    credit(m, tx)
  })
  expect_error(consumer$handle(Message("m1", "a:5")), "boom")
  expect_false(consumer$handle(Message("m1", "a:5")))
  expect_equal(consumer$value("a"), 0)
})
