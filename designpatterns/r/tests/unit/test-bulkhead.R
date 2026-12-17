# Unit tests: Bulkhead and BulkheadRegistry.
#
# Author: Animesh Kumar Dubey

test_that("slots fill first, then the queue, then calls are rejected", {
  b <- Bulkhead$new("payments", 2, 1)
  expect_equal(vapply(c("p1", "p2", "p3", "p4"), b$acquire, character(1), USE.NAMES = FALSE),
               c("active", "active", "queued", "rejected"))
  expect_equal(c(b$active_count(), b$queued_count(), b$rejected_count()), c(2, 1, 1))
  expect_true(b$is_saturated())
})

test_that("release promotes the oldest queued call and returns NULL when nobody waits", {
  b <- Bulkhead$new("payments", 1, 2)
  for (id in c("a", "b", "c")) b$acquire(id)
  expect_equal(b$release("a"), "b")
  expect_equal(b$release("b"), "c")
  expect_null(b$release("c"))
  expect_false(b$is_saturated())
})

test_that("invalid limits and bad ids are errors", {
  expect_error(Bulkhead$new("x", 0, 1), "max_concurrent")
  expect_error(Bulkhead$new("x", 1, -1), "max_queue")
  b <- Bulkhead$new("x", 1, 1)
  b$acquire("a")
  b$acquire("b")
  expect_error(b$acquire("a"), "already")
  expect_error(b$acquire("b"), "already")
  expect_error(b$release("b"), "not active")
  expect_error(b$release("nobody"), "not active")
})

test_that("a rejected id may try again once a slot is free", {
  b <- Bulkhead$new("catalog", 1, 0)
  b$acquire("a")
  expect_equal(b$acquire("b"), "rejected")
  b$release("a")
  expect_equal(b$acquire("b"), "active")
})

test_that("execute runs in a slot, releases it, and rejects when full", {
  b <- Bulkhead$new("payments", 1, 0)
  expect_equal(b$execute(function() 42), 42)
  expect_equal(b$active_count(), 0)
  b$acquire("slow")
  ran <- FALSE
  err <- tryCatch(b$execute(function() ran <<- TRUE), bulkhead_full_error = function(e) e)
  expect_s3_class(err, "bulkhead_full_error")
  expect_equal(err$status, 503L)
  expect_false(ran)
  expect_equal(b$rejected_count(), 1)
})

test_that("execute ids never clash with caller ids", {
  b <- Bulkhead$new("payments", 2, 0)
  b$acquire("<execute-1>")
  expect_equal(b$execute(function() "ok"), "ok")
  expect_null(b$release("<execute-1>"))
})

test_that("the registry keeps one isolated bulkhead per dependency", {
  registry <- BulkheadRegistry$new()
  registry$register("payments", 1, 0)
  registry$register("catalog", 2, 0)
  expect_error(registry$register("catalog", 1, 0), "already registered")
  expect_error(registry$get("shipping"), "no bulkhead")
  registry$get("payments")$acquire("p1")
  expect_equal(registry$get("payments")$acquire("p2"), "rejected")
  expect_equal(registry$get("catalog")$acquire("c1"), "active")
  expect_equal(registry$names(), c("catalog", "payments"))
})
