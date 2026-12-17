# Integration: the Chain of Responsibility walked with the Iterator lesson.
# The chain's handlers, collected by following next_handler(), become a plain
# list. A ForwardIterator over it replays the path the chain walked, and a
# FilterIterator that keeps "handlers that can approve" must yield first the
# very handler the chain picks.
#
# Author: Animesh Kumar Dubey

#' Every handler of a chain, head first.
chain_handlers <- function(head) {
  out <- list()
  h <- head
  while (!is.null(h)) {
    out[[length(out) + 1]] <- h
    h <- h$next_handler()
  }
  out
}

#' Handlers that may approve `amount`, in chain order (a FilterIterator).
able_to_approve <- function(handlers, amount) {
  force(amount)
  FilterIterator$new(ForwardIterator$new(handlers), function(h) h$can_approve(amount))
}

test_that("the filter iterator finds the same approver as the chain", {
  chain <- default_chain()
  handlers <- chain_handlers(chain)
  for (amount in c(0, 99999, 100000, 100001, 500000, 1999999, 2000000, 2000001)) {
    it <- able_to_approve(handlers, amount)
    first <- if (it$has_next()) it$next_item()$name else REJECTED
    expect_equal(first, chain$approve(amount)$approved_by, info = amount)
  }
})

test_that("a forward iterator reproduces the path the chain walked", {
  chain <- default_chain()
  handlers <- chain_handlers(chain)
  for (amount in c(50, 300000, 1500000, 9999999)) {
    it <- ForwardIterator$new(handlers)
    path <- character()
    while (it$has_next()) {
      h <- it$next_item()
      path <- c(path, h$name)
      if (h$can_approve(amount)) break
    }
    expect_equal(path, chain$approve(amount)$path, info = amount)
  }
})

test_that("an audit report lists who may sign each claim", {
  handlers <- chain_handlers(default_chain())
  report <- lapply(c(80000, 450000, 2500000), function(amount) {
    vapply(collect_items(able_to_approve(handlers, amount)), function(h) h$name, character(1))
  })
  expect_equal(report, list(c("TeamLead", "Manager", "Director"), c("Manager", "Director"), character()))
})
