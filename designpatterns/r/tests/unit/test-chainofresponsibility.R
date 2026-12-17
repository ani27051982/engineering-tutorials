# Unit tests: Chain of Responsibility (expense approval).
#
# Author: Animesh Kumar Dubey

#' Names along a chain, by following next_handler().
chain_names <- function(head) {
  out <- character()
  h <- head
  while (!is.null(h)) {
    out <- c(out, h$name)
    h <- h$next_handler()
  }
  out
}

test_that("the default chain is TeamLead -> Manager -> Director", {
  chain <- default_chain()
  expect_equal(chain_names(chain), c("TeamLead", "Manager", "Director"))
  expect_null(chain$next_handler()$next_handler()$next_handler())
})

test_that("each level approves up to and including its limit", {
  chain <- default_chain()
  who <- function(a) chain$approve(a)$approved_by
  expect_equal(who(0), "TeamLead")
  expect_equal(who(100000), "TeamLead")
  expect_equal(who(100001), "Manager")
  expect_equal(who(500000), "Manager")
  expect_equal(who(500001), "Director")
  expect_equal(who(2000000), "Director")
})

test_that("the path lists every handler that looked at the claim", {
  r <- default_chain()$approve(600000)
  expect_equal(r$path, c("TeamLead", "Manager", "Director"))
  expect_true(r$approved)
})

test_that("over every limit is rejected after the whole chain", {
  r <- default_chain()$approve(2000001)
  expect_equal(r$approved_by, REJECTED)
  expect_false(r$approved)
  expect_equal(r$path, c("TeamLead", "Manager", "Director"))
})

test_that("a negative or non-whole amount is an error", {
  chain <- default_chain()
  expect_error(chain$approve(-1), class = "invalid_amount_error")
  expect_error(chain$approve(1.5), class = "invalid_amount_error")
  expect_error(chain$approve(NA), class = "invalid_amount_error")
  expect_error(chain$approve("100"), class = "invalid_amount_error")
})

test_that("set_next returns its argument so links read left to right", {
  lead <- TeamLead$new()
  manager <- Manager$new()
  expect_identical(lead$set_next(manager), manager)
  expect_identical(lead$next_handler(), manager)
})

test_that("approve can start in the middle of the chain", {
  manager <- Manager$new()
  manager$set_next(Director$new())
  r <- manager$approve(50)
  expect_equal(r$approved_by, "Manager")
  expect_equal(r$path, "Manager")
})

test_that("overriding can_approve changes one handler only", {
  # A manager on leave never approves and always passes the claim on.
  OnLeave <- R6::R6Class("OnLeave", inherit = Manager, public = list(
    can_approve = function(amount_cents) FALSE
  ))
  lead <- TeamLead$new()
  lead$set_next(OnLeave$new())$set_next(Director$new())
  r <- lead$approve(200000)
  expect_equal(r$approved_by, "Director")
  expect_equal(r$path, c("TeamLead", "Manager", "Director"))
})
