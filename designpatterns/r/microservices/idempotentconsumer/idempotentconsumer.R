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
