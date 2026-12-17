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
