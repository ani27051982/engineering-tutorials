# Event Sourcing pattern: a bank account's state is never stored. Only its
# events are, in an append-only EventStore with one stream per account and a
# version per stream. State is rebuilt by replaying the stream.
#
# Events are lists with a `type`: account_opened(owner), money_deposited(),
# money_withdrawn(), account_closed(). Every append carries the version the
# writer read (optimistic concurrency): if another writer appended in between,
# the append fails with a `concurrency_conflict_error` and writes nothing.
#
# Business errors are conditions of class "account_error" plus one of
# unknown_account_error, account_closed_error, account_exists_error,
# invalid_amount_error, insufficient_funds_error, non_zero_balance_error.
#
# The compact lesson; system-design/event-sourcing-cqrs goes further.
#
# Author: Animesh Kumar Dubey

es_is_whole <- function(x) {
  is.numeric(x) && length(x) == 1 && !is.na(x) && is.finite(x) && x == round(x)
}

es_account_error <- function(class, msg) stop(errorCondition(msg, class = c(class, "account_error")))

#' Event: the account exists from now on.
account_opened <- function(owner) list(type = "AccountOpened", owner = owner)
#' Event: money came in.
money_deposited <- function(amount_cents) list(type = "MoneyDeposited", amount_cents = as.numeric(amount_cents))
#' Event: money went out.
money_withdrawn <- function(amount_cents) list(type = "MoneyWithdrawn", amount_cents = as.numeric(amount_cents))
#' Event: no more commands are accepted.
account_closed <- function() list(type = "AccountClosed")

#' Append-only storage for event streams with per-stream versions.
#'
#' Stored events are list(stream_id, version, position, event): `version` is
#' 1-based per stream, `position` 1-based across all streams. Any list can be
#' an event, so other aggregates reuse the store.
EventStore <- R6::R6Class(
  "EventStore",
  public = list(
    #' @description Number of events in a stream (0 if it does not exist).
    #' @param stream_id Stream id.
    #' @return Integer.
    version = function(stream_id) length(private$streams[[stream_id]]),

    #' @description Append events atomically if the stream is still at
    #'   `expected_version`.
    #' @param stream_id Stream id.
    #' @param expected_version The version the writer read.
    #' @param events Non-empty list of events.
    #' @return The new version.
    append = function(stream_id, expected_version, events) {
      if (length(events) == 0) {
        stop(errorCondition("cannot append an empty event list", class = "invalid_argument_error"))
      }
      actual <- self$version(stream_id)
      if (expected_version != actual) {
        stop(errorCondition(
          sprintf("stream %s is at version %d, not %s", stream_id, actual, expected_version),
          stream_id = stream_id, expected = expected_version, actual = actual,
          class = "concurrency_conflict_error"))
      }
      # Nothing above writes, so a failure leaves the store untouched; below,
      # all events are written.
      stream <- private$streams[[stream_id]]
      if (is.null(stream)) stream <- list()
      for (event in events) {
        recorded <- list(stream_id = stream_id, version = length(stream) + 1L,
                         position = length(private$all) + 1L, event = event)
        stream[[length(stream) + 1L]] <- recorded
        private$all[[length(private$all) + 1L]] <- recorded
      }
      private$streams[[stream_id]] <- stream
      length(stream)
    },

    #' @description The stored events of a stream, oldest first.
    #' @param stream_id Stream id.
    #' @return List (empty if unknown).
    read_stream = function(stream_id) {
      stream <- private$streams[[stream_id]]
      if (is.null(stream)) list() else stream
    },

    #' @description Every stored event with position > `after_position`.
    #' @param after_position Last position already seen (0 for all).
    #' @return List, in position order.
    read_all = function(after_position = 0) {
      if (after_position >= length(private$all)) return(list())
      private$all[seq.int(after_position + 1, length(private$all))]
    }
  ),
  private = list(streams = list(), all = list())
)

#' Current state of an account, rebuilt from its events. Never stored.
#'
#' `BankAccount$new(account_id, recorded)` replays the stored events. Applying
#' never validates: a stored event already happened. The decisions deposit(),
#' withdraw() and close() return the events that should happen and change
#' nothing.
BankAccount <- R6::R6Class(
  "BankAccount",
  public = list(
    #' @field account_id Account (= stream) id.
    account_id = NULL,
    #' @field owner Account holder.
    owner = NULL,
    #' @field balance_cents Balance.
    balance_cents = 0,
    #' @field is_open FALSE before opening and after closing.
    is_open = FALSE,
    #' @field version Version of the last applied event (0: does not exist).
    version = 0L,

    #' @description Replay stored events.
    #' @param account_id Account id.
    #' @param recorded List of stored events, oldest first.
    initialize = function(account_id, recorded = list()) {
      self$account_id <- account_id
      for (r in recorded) {
        e <- r$event
        switch(e$type,
          AccountOpened = { self$owner <- e$owner; self$is_open <- TRUE },
          MoneyDeposited = self$balance_cents <- self$balance_cents + e$amount_cents,
          MoneyWithdrawn = self$balance_cents <- self$balance_cents - e$amount_cents,
          AccountClosed = self$is_open <- FALSE
        )
        self$version <- r$version
      }
    },

    #' @description Decide a deposit.
    #' @param amount_cents Whole number > 0.
    #' @return list(money_deposited(amount_cents)).
    deposit = function(amount_cents) {
      private$check_open()
      private$check_amount(amount_cents)
      list(money_deposited(amount_cents))
    },

    #' @description Decide a withdrawal (no overdraft; the whole balance is fine).
    #' @param amount_cents Whole number > 0.
    #' @return list(money_withdrawn(amount_cents)).
    withdraw = function(amount_cents) {
      private$check_open()
      private$check_amount(amount_cents)
      if (amount_cents > self$balance_cents) {
        es_account_error("insufficient_funds_error",
                         sprintf("balance %s, requested %s", self$balance_cents, amount_cents))
      }
      list(money_withdrawn(amount_cents))
    },

    #' @description Decide closing (needs a zero balance).
    #' @return list(account_closed()).
    close = function() {
      private$check_open()
      if (self$balance_cents != 0) {
        es_account_error("non_zero_balance_error", sprintf("balance is %s", self$balance_cents))
      }
      list(account_closed())
    }
  ),
  private = list(
    # Check order: unknown, closed, amount, balance.
    check_open = function() {
      if (self$version == 0) es_account_error("unknown_account_error", sprintf("unknown account %s", self$account_id))
      if (!self$is_open) es_account_error("account_closed_error", sprintf("account %s is closed", self$account_id))
    },
    check_amount = function(amount_cents) {
      if (!es_is_whole(amount_cents) || amount_cents <= 0) {
        es_account_error("invalid_amount_error", "amount must be a whole number > 0")
      }
    }
  )
)

#' Application service: load, decide, append with the loaded version.
AccountService <- R6::R6Class(
  "AccountService",
  public = list(
    #' @description Create the service.
    #' @param store EventStore.
    initialize = function(store) private$store <- store,

    #' @description Replay an account.
    #' @param account_id Account id.
    #' @return BankAccount.
    load = function(account_id) BankAccount$new(account_id, private$store$read_stream(account_id)),

    #' @description Start a new stream.
    #' @param account_id Account id (no events yet).
    #' @param owner Holder.
    #' @return The new version (1).
    open_account = function(account_id, owner) {
      if (private$store$version(account_id) != 0) {
        es_account_error("account_exists_error", sprintf("account %s already exists", account_id))
      }
      private$store$append(account_id, 0L, list(account_opened(owner)))
    },

    #' @description Deposit.
    #' @param account_id Account id.
    #' @param amount_cents Amount.
    #' @return The new version.
    deposit = function(account_id, amount_cents) private$decide(account_id, function(a) a$deposit(amount_cents)),

    #' @description Withdraw.
    #' @param account_id Account id.
    #' @param amount_cents Amount.
    #' @return The new version.
    withdraw = function(account_id, amount_cents) private$decide(account_id, function(a) a$withdraw(amount_cents)),

    #' @description Close.
    #' @param account_id Account id.
    #' @return The new version.
    close_account = function(account_id) private$decide(account_id, function(a) a$close()),

    #' @description Balance after replaying every event.
    #' @param account_id Account id.
    #' @return Cents.
    balance = function(account_id) {
      account <- self$load(account_id)
      if (account$version == 0) es_account_error("unknown_account_error", sprintf("unknown account %s", account_id))
      account$balance_cents
    },

    #' @description Event type names of the stream, oldest first.
    #' @param account_id Account id.
    #' @return Character vector (empty if unknown).
    history = function(account_id) {
      vapply(private$store$read_stream(account_id), function(r) r$event$type, character(1))
    }
  ),
  private = list(
    store = NULL,
    decide = function(account_id, decision) {
      account <- self$load(account_id)
      events <- decision(account)
      # Append with the version we decided on: if another writer got in first,
      # the state we checked may be stale, so the append must fail.
      private$store$append(account_id, account$version, events)
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Event Sourcing lesson: runs only when this file is executed.
#'
#' Stores a bank account as a stream of events, rebuilds its balance by
#' replaying them, and shows the business-rule and optimistic-concurrency errors.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/eventsourcing/eventsourcing.R
#'
#' load_all.R, run_tests.R, source() and sys.source() all evaluate this file
#' inside a function call, so sys.nframe() is above 0 there and the block is
#' skipped; only `Rscript <file>` runs it at the top level (frame 0). The demo
#' lives in local(), so it adds no top-level names.
if (sys.nframe() == 0L) local({
  # Walk up from this script's own path to the folder holding load_all.R,
  # then load every lesson into this local scope (some lessons reuse helpers
  # from others, e.g. http_response() from apigateway.R).
  script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
  dir <- if (length(script)) dirname(normalizePath(sub("^--file=", "", script[[1]]))) else getwd()
  while (!file.exists(file.path(dir, "load_all.R"))) {
    if (dirname(dir) == dir) stop("load_all.R not found above this script")
    dir <- dirname(dir)
  }
  source(file.path(dir, "load_all.R"), local = environment())
  # Print one "step -> result" line; catch an error and print it instead.
  show <- function(step, value) {
    text <- vapply(as.list(value), function(v) paste(format(v, scientific = FALSE, trim = TRUE), collapse = " "), "")
    cat(step, " -> ", if (length(text)) paste(text, collapse = ", ") else "(none)", "\n", sep = "")
  }
  attempt <- function(expr) tryCatch(expr, error = function(e) paste("error:", conditionMessage(e)))

  cat("== Event Sourcing ==\n")
  store <- EventStore$new()
  bank <- AccountService$new(store)
  bank$open_account("acc-1", "Asha")
  bank$deposit("acc-1", 10000)
  bank$withdraw("acc-1", 2500)
  bank$deposit("acc-1", 500)
  show("history('acc-1')", bank$history("acc-1"))
  # There is no balance column: the balance is the replay of the stream.
  show("balance('acc-1') (replayed)", bank$balance("acc-1"))
  show("store$version('acc-1')", store$version("acc-1"))
  # Time travel: replay only the first two events.
  show("balance after the first 2 events", BankAccount$new("acc-1", store$read_stream("acc-1")[1:2])$balance_cents)
  show("withdraw('acc-1', 99999)", attempt(bank$withdraw("acc-1", 99999)))
  # Two writers load version 4; the second append is rejected.
  first <- bank$load("acc-1"); second <- bank$load("acc-1")
  store$append("acc-1", first$version, first$withdraw(1000))
  show("stale writer appends at version 4", attempt(store$append("acc-1", second$version, second$withdraw(1000))))
  show("close_account('acc-1') with money left", attempt(bank$close_account("acc-1")))
  bank$withdraw("acc-1", bank$balance("acc-1"))
  bank$close_account("acc-1")
  show("empty and close; deposit('acc-1', 100)", attempt(bank$deposit("acc-1", 100)))
  show("store$read_all() event count (all streams)", length(store$read_all()))
})
