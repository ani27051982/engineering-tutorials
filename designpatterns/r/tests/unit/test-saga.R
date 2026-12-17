# Unit tests: Saga orchestrator.
#
# Author: Animesh Kumar Dubey

#' Step that sets ctx[[name]] to TRUE (or fails); compensation sets FALSE.
step <- function(name, fail = FALSE) {
  saga_step(name,
            action = function(ctx) if (fail) stop(paste(name, "failed")) else ctx[[name]] <- TRUE,
            compensate = function(ctx) ctx[[name]] <- FALSE)
}

test_that("all steps succeed -> COMPLETED", {
  res <- SagaOrchestrator$new(list(step("a"), step("b")))$execute()
  expect_equal(res$status, "COMPLETED")
  expect_equal(res$log, c("do:a", "do:b"))
  expect_null(res$error)
})

test_that("failure compensates completed steps in reverse", {
  res <- SagaOrchestrator$new(list(step("a"), step("b"), step("c", fail = TRUE)))$execute()
  expect_equal(res$status, "COMPENSATED")
  expect_equal(res$log, c("do:a", "do:b", "fail:c", "undo:b", "undo:a"))
  expect_false(res$context$a)
  expect_equal(conditionMessage(res$error), "c failed")
})

test_that("first step failing compensates nothing", {
  res <- SagaOrchestrator$new(list(step("a", fail = TRUE), step("b")))$execute()
  expect_equal(res$log, "fail:a")
})

test_that("steps share a context", {
  saga <- SagaOrchestrator$new()
  saga$add_step(saga_step("make", function(ctx) ctx$id <- "x1"))
  saga$add_step(saga_step("use", function(ctx) ctx$seen <- ctx$id))
  ctx <- new.env()
  saga$execute(ctx)
  expect_equal(ctx$seen, "x1")
})

test_that("compensation failure is logged and the rest still compensate", {
  bad_undo <- saga_step("b", function(ctx) NULL, function(ctx) stop("cannot undo"))
  res <- SagaOrchestrator$new(list(step("a"), bad_undo, step("c", fail = TRUE)))$execute()
  expect_equal(res$status, "COMPENSATION_FAILED")
  expect_equal(res$log, c("do:a", "do:b", "fail:c", "undo_failed:b", "undo:a"))
})

test_that("only saga_step objects are accepted", {
  expect_error(SagaOrchestrator$new()$add_step(list(name = "x")), "saga_step")
})
