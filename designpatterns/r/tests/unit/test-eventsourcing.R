# Unit tests: Event Sourcing.
#
# Author: Animesh Kumar Dubey

test_that("the store versions streams and numbers positions globally", {
  store <- EventStore$new()
  expect_equal(store$version("a"), 0)
  expect_equal(store$append("a", 0, list(account_opened("ann"), money_deposited(5))), 2)
  expect_equal(store$append("b", 0, list(account_opened("bob"))), 1)
  all <- store$read_all()
  expect_equal(vapply(all, function(r) r$position, 0L), 1:3)
  expect_equal(vapply(all, function(r) r$stream_id, ""), c("a", "a", "b"))
  expect_equal(store$read_stream("a")[[2]]$version, 2)
  expect_length(store$read_all(2), 1)
  expect_length(store$read_stream("nobody"), 0)
})

test_that("an append with a stale version is a conflict and writes nothing", {
  store <- EventStore$new()
  store$append("a", 0, list(account_opened("ann")))
  err <- tryCatch(store$append("a", 0, list(money_deposited(1))), error = function(e) e)
  expect_s3_class(err, "concurrency_conflict_error")
  expect_equal(list(err$stream_id, err$expected, err$actual), list("a", 0, 1L))
  expect_equal(store$version("a"), 1)
  expect_error(store$append("a", 1, list()), class = "invalid_argument_error")
})

test_that("the balance is rebuilt by replaying events", {
  accounts <- AccountService$new(EventStore$new())
  expect_equal(accounts$open_account("a1", "ann"), 1)
  expect_equal(accounts$deposit("a1", 5000), 2)
  expect_equal(accounts$withdraw("a1", 1200), 3)
  expect_equal(accounts$balance("a1"), 3800)
  expect_equal(accounts$history("a1"), c("AccountOpened", "MoneyDeposited", "MoneyWithdrawn"))
  account <- accounts$load("a1")
  expect_equal(list(account$owner, account$is_open, account$version), list("ann", TRUE, 3L))
})

test_that("withdrawing the whole balance is allowed, one cent more is not", {
  accounts <- AccountService$new(EventStore$new())
  accounts$open_account("a1", "ann")
  accounts$deposit("a1", 1000)
  expect_error(accounts$withdraw("a1", 1001), class = "insufficient_funds_error")
  accounts$withdraw("a1", 1000)
  expect_equal(accounts$balance("a1"), 0)
})

test_that("business rules are checked in order: unknown, closed, amount, balance", {
  accounts <- AccountService$new(EventStore$new())
  expect_error(accounts$deposit("ghost", -1), class = "unknown_account_error")
  expect_error(accounts$balance("ghost"), class = "unknown_account_error")
  expect_equal(accounts$history("ghost"), character())
  accounts$open_account("a1", "ann")
  expect_error(accounts$open_account("a1", "bob"), class = "account_exists_error")
  expect_error(accounts$deposit("a1", 0), class = "invalid_amount_error")
  expect_error(accounts$withdraw("a1", -5), class = "invalid_amount_error")
  accounts$deposit("a1", 10)
  expect_error(accounts$close_account("a1"), class = "non_zero_balance_error")
  accounts$withdraw("a1", 10)
  expect_equal(accounts$close_account("a1"), 4)
  expect_error(accounts$deposit("a1", -1), class = "account_closed_error")
  expect_error(accounts$open_account("a1", "ann"), class = "account_error")
})

test_that("decisions return events and change nothing", {
  account <- BankAccount$new("a1", list(
    list(stream_id = "a1", version = 1L, position = 1L, event = account_opened("ann")),
    list(stream_id = "a1", version = 2L, position = 2L, event = money_deposited(100))))
  expect_equal(account$withdraw(40), list(money_withdrawn(40)))
  expect_equal(account$balance_cents, 100)
  expect_equal(account$version, 2L)
})
