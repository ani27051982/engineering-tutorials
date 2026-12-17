# Idempotent Consumer pattern: brokers deliver *at least once*, so the same
# message can arrive twice. The consumer remembers the ids it has processed
# and skips a message whose id it already knows. Two details make or break it:
#
# 1. Same transaction. The handler writes through a ConsumerTransaction; its
#    writes and the message id are committed together, only if the handler
#    succeeds. RecordFirstConsumer (DO NOT COPY) records the id first: when the
#    effect then fails, the redelivery is skipped and the effect is lost.
# 2. Bounded memory. Ids are forgotten `retention_ms` after they were
#    processed, on an injected clock (a function returning ms). An id exactly
#    `retention_ms` old is forgotten; a duplicate does not refresh the time.
#
# (IdempotentConsumer in ../outbox is the minimal version without these two.)
#
# Author: Animesh Kumar Dubey

#' A delivered message.
#' @param message_id De-duplication key.
#' @param body Payload.
#' @return list(message_id, body).
Message <- function(message_id, body) list(message_id = message_id, body = body)

#' Writes staged by a handler; they become visible only on commit.
ConsumerTransaction <- R6::R6Class(
  "ConsumerTransaction",
  public = list(
    #' @description Start a transaction over committed state.
    #' @param committed Named list of committed values.
    initialize = function(committed) private$committed <- committed,
    #' @description Value as this transaction sees it (0 if absent).
    #' @param key Key.
    #' @return Number.
    get = function(key) {
      value <- private$writes[[key]]
      if (is.null(value)) value <- private$committed[[key]]
      if (is.null(value)) 0 else value
    },
    #' @description Stage `key = value`.
    #' @param key Key.
    #' @param value Number.
    #' @return The transaction, invisibly.
    put = function(key, value) {
      private$writes[[key]] <- as.numeric(value)
      invisible(self)
    },
    #' @description The staged writes.
    #' @return Named list.
    staged = function() private$writes
  ),
  private = list(committed = NULL, writes = list())
)

#' Runs a handler at most once per message id within the retention window.
#'
#' `handler(message, tx)` performs the side effect through `tx` and signals an
#' error to fail.
IdempotentMessageConsumer <- R6::R6Class(
  "IdempotentMessageConsumer",
  public = list(
    #' @description Create a consumer.
    #' @param handler function(message, tx).
    #' @param clock function() returning the current time in ms.
    #' @param retention_ms How long ids are remembered (> 0).
    initialize = function(handler, clock, retention_ms) {
      if (!is.numeric(retention_ms) || length(retention_ms) != 1 || is.na(retention_ms) || retention_ms <= 0) {
        stop(errorCondition("retention_ms must be > 0", class = "invalid_argument_error"))
      }
      private$handler <- handler
      private$clock <- clock
      private$retention_ms <- retention_ms
    },

    #' @description Process a message unless its id was seen.
    #' @param message list(message_id, body).
    #' @return TRUE if processed, FALSE for a duplicate. A handler error is
    #'   re-signalled after discarding its writes; the id is not recorded.
    handle = function(message) {
      private$forget_expired()
      if (message$message_id %in% names(private$processed_at)) {
        private$duplicate_count <- private$duplicate_count + 1L
        return(FALSE)
      }
      tx <- ConsumerTransaction$new(private$state)
      private$handler(message, tx) # an error leaves private$state untouched
      # Commit: the effect and the id in one step. A real service does this in
      # one database transaction (a processed_messages table next to its data).
      writes <- tx$staged()
      private$state[names(writes)] <- writes
      private$processed_at[[message$message_id]] <- private$clock()
      TRUE
    },

    #' @description Committed value (0 if absent).
    #' @param key Key.
    #' @return Number.
    value = function(key) {
      value <- private$state[[key]]
      if (is.null(value)) 0 else value
    },

    #' @description How many ids are remembered after forgetting expired ones.
    #' @return Integer.
    remembered = function() {
      private$forget_expired()
      length(private$processed_at)
    },

    #' @description How many duplicates were skipped.
    #' @return Integer.
    duplicates = function() private$duplicate_count
  ),
  private = list(
    handler = NULL, clock = NULL, retention_ms = NULL,
    state = list(),
    processed_at = numeric(), # message id -> time processed
    duplicate_count = 0L,
    forget_expired = function() {
      now <- private$clock()
      private$processed_at <- private$processed_at[now - private$processed_at < private$retention_ms]
    }
  )
)

#' DO NOT COPY: records the id *before* the side effect. If the handler fails
#' after the id was recorded, the redelivery is skipped and the effect is lost.
RecordFirstConsumer <- R6::R6Class(
  "RecordFirstConsumer",
  public = list(
    #' @description Wrap a handler.
    #' @param handler function(message, tx).
    initialize = function(handler) private$handler <- handler,
    #' @description Record the id, then run the handler (the wrong order).
    #' @param message list(message_id, body).
    #' @return TRUE if processed, FALSE for a duplicate.
    handle = function(message) {
      if (message$message_id %in% private$seen) return(FALSE)
      private$seen <- c(private$seen, message$message_id) # BUG: before the effect succeeded
      tx <- ConsumerTransaction$new(private$state)
      private$handler(message, tx)
      writes <- tx$staged()
      private$state[names(writes)] <- writes
      TRUE
    },
    #' @description Committed value (0 if absent).
    #' @param key Key.
    #' @return Number.
    value = function(key) {
      value <- private$state[[key]]
      if (is.null(value)) 0 else value
    }
  ),
  private = list(handler = NULL, state = list(), seen = character())
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Idempotent Consumer lesson: runs only when this file is executed.
#'
#' Applies payment messages once even when the broker redelivers them, records
#' the id together with the effect, forgets ids after the retention window, and
#' contrasts the record-first bug.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/idempotentconsumer/idempotentconsumer.R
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

  cat("== Idempotent Consumer ==\n")
  now <- 0
  credit <- function(message, tx) {
    if (message$body$amount < 0) stop("negative amount")
    tx$put("balance", tx$get("balance") + message$body$amount)
  }
  consumer <- IdempotentMessageConsumer$new(credit, clock = function() now, retention_ms = 60000)
  show("handle(m-1 +100)", consumer$handle(Message("m-1", list(amount = 100))))
  show("handle(m-2 +50)", consumer$handle(Message("m-2", list(amount = 50))))
  # Redelivery of m-1: skipped, the balance does not double count.
  show("handle(m-1 +100) again", consumer$handle(Message("m-1", list(amount = 100))))
  show("balance / duplicates", c(consumer$value("balance"), consumer$duplicates()))
  # A failing handler records neither the effect nor the id, so a retry works.
  show("handle(m-3 -5) fails", attempt(consumer$handle(Message("m-3", list(amount = -5)))))
  show("remembered ids (m-3 not recorded)", consumer$remembered())
  # Edge case: after the retention window the id is forgotten.
  now <- 60000
  show("t=60 s: remembered ids", consumer$remembered())
  show("handle(m-1 +100) after retention (applied again)", consumer$handle(Message("m-1", list(amount = 100))))
  # The bug: marking the id BEFORE the effect loses a message whose first try failed.
  attempts <- 0
  flaky <- function(message, tx) {
    attempts <<- attempts + 1
    if (attempts == 1) stop("db timeout")
    tx$put("balance", tx$get("balance") + message$body$amount)
  }
  buggy <- RecordFirstConsumer$new(flaky)
  attempt(buggy$handle(Message("m-9", list(amount = 70))))
  show("RecordFirstConsumer: first try fails, retry returns", buggy$handle(Message("m-9", list(amount = 70))))
  show("RecordFirstConsumer balance (70 was lost)", buggy$value("balance"))
  show("retention_ms = 0", attempt(IdempotentMessageConsumer$new(credit, function() 0, 0)))
})
