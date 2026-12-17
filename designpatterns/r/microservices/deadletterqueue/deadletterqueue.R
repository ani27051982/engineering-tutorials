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

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Dead Letter Queue lesson: runs only when this file is executed.
#'
#' Retries failing messages at the tail of a WorkQueue, parks a poison message
#' in the DeadLetterQueue after max_attempts, then redrives it once fixed.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/deadletterqueue/deadletterqueue.R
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

  cat("== Dead Letter Queue ==\n")
  queue <- WorkQueue$new()
  dlq <- DeadLetterQueue$new()
  bad_skus <- "SKU-404"
  handler <- function(message) if (message$body %in% bad_skus) stop(sprintf("unknown sku %s", message$body))
  consumer <- RetryingConsumer$new(queue, dlq, handler, max_attempts = 3)
  queue$publish("m-1", "SKU-1"); queue$publish("m-2", "SKU-404"); queue$publish("m-3", "SKU-3")
  deliveries <- consumer$drain()
  # A failing message goes to the back, so it does not block m-3.
  show("drain() deliveries", vapply(deliveries, function(d) sprintf("%s#%d %s", d$message_id, d$attempt, d$outcome), ""))
  show("acked()", consumer$acked())
  letter <- dlq$entries()[[1]]
  show("dlq entry", sprintf("%s after %d attempts: %s", letter$message_id, letter$attempts, letter$reason))
  # After fixing the cause, redrive puts the message back with a fresh count.
  bad_skus <- character()
  show("fix the sku; dlq$redrive(queue)", dlq$redrive(queue))
  show("drain() again", vapply(consumer$drain(), function(d) sprintf("%s#%d %s", d$message_id, d$attempt, d$outcome), ""))
  show("dlq size / queue depth", c(dlq$size(), queue$depth()))
  show("process_next() on an empty queue is NULL", is.null(consumer$process_next()))
  show("max_attempts = 0", attempt(RetryingConsumer$new(queue, dlq, handler, 0)))
})
