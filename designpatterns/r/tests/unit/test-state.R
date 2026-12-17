# Unit tests: State (order lifecycle).
#
# Author: Animesh Kumar Dubey

test_that("a new order starts in NEW", {
  expect_equal(Order$new()$state(), "NEW")
})

test_that("happy path walks through every state", {
  o <- Order$new()
  expect_equal(o$pay(), "PAID")
  expect_equal(o$ship(), "SHIPPED")
  expect_equal(o$deliver(), "DELIVERED")
  expect_equal(o$history(), c("NEW", "PAID", "SHIPPED", "DELIVERED"))
})

test_that("cancel is allowed from NEW and PAID only", {
  expect_equal(Order$new()$cancel(), "CANCELLED")
  o <- Order$new()
  o$pay()
  expect_equal(o$cancel(), "CANCELLED")
  o2 <- Order$new()
  o2$pay()
  o2$ship()
  expect_error(o2$cancel(), class = "invalid_transition_error")
})

test_that("invalid events error and leave the state unchanged", {
  o <- Order$new()
  err <- tryCatch(o$ship(), invalid_transition_error = function(e) e)
  expect_equal(err$event, "ship")
  expect_equal(err$state, "NEW")
  expect_equal(o$state(), "NEW")
  expect_error(o$handle("refund"), class = "invalid_transition_error")
  expect_equal(o$state(), "NEW")
})

test_that("terminal states reject every event", {
  o <- Order$new()
  o$cancel()
  for (e in c("pay", "ship", "deliver", "cancel")) {
    expect_error(o$handle(e), class = "invalid_transition_error")
  }
  expect_true(CancelledState$new()$is_terminal())
  expect_false(PaidState$new()$is_terminal())
})

test_that("each state is its own class (no central switch)", {
  o <- Order$new()
  expect_s3_class(NewState$new(), "OrderState")
  expect_s3_class(NewState$new()$pay(o), "PaidState")
})

test_that("restore jumps back to a saved state for undo", {
  o <- Order$new()
  saved <- o$state()
  o$pay()
  o$restore(saved)
  expect_equal(o$state(), "NEW")
  expect_error(o$restore("LOST"), "unknown order state")
})
