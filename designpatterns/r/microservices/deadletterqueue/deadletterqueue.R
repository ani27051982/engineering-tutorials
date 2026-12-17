# Dead Letter Queue pattern: a poison message can never be processed as it is.
# Retrying it forever wastes work and, in an ordered queue, blocks everything
# behind it.
#
# RetryingConsumer gives each message at most `max_attempts` deliveries. A
# failed message goes back to the TAIL of the WorkQueue, so the messages behind
# it keep flowing. When the last attempt fails, the message moves to the
# DeadLetterQueue with the error message and the attempt count. Once the cause
# is fixed, redrive() puts the messages back with a fresh attempt budget.
#
# Messages are list(message_id, body, attempts); deliveries are
# list(message_id, outcome, attempt) with outcome "acked", "retried" or
# "dead_lettered"; dead letters are list(message_id, body, reason, attempts).
#
# Author: Animesh Kumar Dubey

#' FIFO of messages waiting to be processed.
WorkQueue <- R6::R6Class(
  "WorkQueue",
  public = list(
    #' @description Add a message at the tail (the same id may come twice).
    #' @param message_id Id.
    #' @param body Payload.
    #' @return The queue, invisibly.
    publish = function(message_id, body) {
      self$requeue(list(message_id = message_id, body = body, attempts = 0L))
    },
    #' @description Put a message at the tail, keeping its attempt count.
    #' @param message Queue message.
    #' @return The queue, invisibly.
    requeue = function(message) {
      private$messages[[length(private$messages) + 1L]] <- message
      invisible(self)
    },
    #' @description Remove and return the head.
    #' @return Queue message or NULL when empty.
    take = function() {
      if (length(private$messages) == 0) return(NULL)
      head <- private$messages[[1]]
      private$messages <- private$messages[-1]
      head
    },
    #' @description Messages waiting.
    #' @return Integer.
    depth = function() length(private$messages)
  ),
  private = list(messages = list())
)

#' Messages that used up their attempts, in the order they died.
DeadLetterQueue <- R6::R6Class(
  "DeadLetterQueue",
  public = list(
    #' @description Park a dead letter.
    #' @param letter list(message_id, body, reason, attempts).
    #' @return The DLQ, invisibly.
    add = function(letter) {
      private$letters[[length(private$letters) + 1L]] <- letter
      invisible(self)
    },
    #' @description The dead letters, oldest first.
    #' @return List.
    entries = function() private$letters,
    #' @description Number of dead letters.
    #' @return Integer.
    size = function() length(private$letters),
    #' @description Move every dead letter back to `into` with attempts reset.
    #' @param into WorkQueue.
    #' @return How many were moved.
    redrive = function(into) {
      count <- length(private$letters)
      for (letter in private$letters) {
        into$requeue(list(message_id = letter$message_id, body = letter$body, attempts = 0L))
      }
      private$letters <- list()
      count
    }
  ),
  private = list(letters = list())
)

#' Delivers messages to a handler with at most `max_attempts` tries each.
RetryingConsumer <- R6::R6Class(
  "RetryingConsumer",
  public = list(
    #' @description Create a consumer.
    #' @param queue WorkQueue.
    #' @param dead_letters DeadLetterQueue.
    #' @param handler function(message); an error means failure, its message
    #'   is the reason.
    #' @param max_attempts Whole number >= 1.
    initialize = function(queue, dead_letters, handler, max_attempts) {
      if (!is.numeric(max_attempts) || length(max_attempts) != 1 || is.na(max_attempts) ||
          max_attempts < 1 || max_attempts != round(max_attempts)) {
        stop(errorCondition("max_attempts must be a whole number >= 1", class = "invalid_argument_error"))
      }
      private$queue <- queue
      private$dead_letters <- dead_letters
      private$handler <- handler
      private$max_attempts <- max_attempts
    },

    #' @description Deliver the head message once.
    #' @return list(message_id, outcome, attempt), or NULL if the queue is empty.
    process_next = function() {
      message <- private$queue$take()
      if (is.null(message)) return(NULL)
      message$attempts <- message$attempts + 1L
      reason <- tryCatch({
        private$handler(message)
        NULL
      }, error = function(e) conditionMessage(e))
      outcome <- if (is.null(reason)) {
        private$acked_ids <- c(private$acked_ids, message$message_id)
        "acked"
      } else if (message$attempts >= private$max_attempts) {
        private$dead_letters$add(list(message_id = message$message_id, body = message$body,
                                      reason = reason, attempts = message$attempts))
        "dead_lettered"
      } else {
        # Back of the queue, not the front: the messages behind a poison
        # message keep flowing while it waits for its next attempt.
        private$queue$requeue(message)
        "retried"
      }
      list(message_id = message$message_id, outcome = outcome, attempt = message$attempts)
    },

    #' @description Process until the queue is empty. Always ends: each
    #'   message is acked or dead-lettered within `max_attempts` deliveries.
    #' @return List of deliveries, in order.
    drain = function() {
      deliveries <- list()
      while (!is.null(d <- self$process_next())) deliveries[[length(deliveries) + 1L]] <- d
      deliveries
    },

    #' @description Ids of successfully processed messages, in order.
    #' @return Character vector.
    acked = function() private$acked_ids
  ),
  private = list(queue = NULL, dead_letters = NULL, handler = NULL, max_attempts = NULL,
                 acked_ids = character())
)
