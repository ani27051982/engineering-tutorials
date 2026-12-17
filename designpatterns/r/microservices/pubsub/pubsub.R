# Publish-Subscribe pattern through a broker: asynchronous, buffered fan-out.
#
# Publishers send to topics such as "orders.created"; each subscription has a
# pattern and its own queue, so every matching subscription gets its own copy.
# Consumers pull with poll(), acknowledge with ack(), and anything not
# acknowledged within the visibility timeout is delivered again
# (at-least-once delivery).
#
# Compare the behavioral observer EventBus: it calls every handler
# synchronously inside publish() and stores nothing. Here publish() only
# enqueues; consumers read later, at their own pace, and a consumer that
# crashes before ack() gets the message again.
#
#   * Topics and patterns are dot-separated segments; no segment may be empty,
#     a topic may not contain "*", and in a pattern a segment containing "*"
#     must be exactly "*".
#   * "*" matches exactly one segment: "orders.*" matches "orders.created",
#     not "orders" nor "orders.created.eu".
#   * poll() scans from the oldest message and takes those that are ready or
#     whose visibility timeout has passed (visible_at <= now), so a
#     redelivered message comes before newer ones.
#
# No dead-letter queue and no retention for late subscribers (see README).
# Behaviour matches fixtures/regression/pubsub.json.
#
# Author: Animesh Kumar Dubey

# Split on "." keeping empty segments: strsplit() alone drops a trailing empty
# piece, which would make "orders." look valid.
pubsub_segments <- function(name) strsplit(paste0(name, "."), ".", fixed = TRUE)[[1]]

#' Does a pattern match a topic? "*" matches exactly one segment.
#'
#' @param pattern Subscription pattern, e.g. "orders.*".
#' @param topic Topic, e.g. "orders.created".
#' @return TRUE or FALSE.
#' @examples
#' topic_matches("orders.*", "orders.created")    # TRUE
#' topic_matches("orders.*", "orders.created.eu") # FALSE
topic_matches <- function(pattern, topic) {
  p <- pubsub_segments(pattern)
  t <- pubsub_segments(topic)
  # Equal segment counts first: that is what stops "orders.*" matching
  # "orders" or "orders.created.eu".
  length(p) == length(t) && all(p == "*" | p == t)
}

pubsub_validate <- function(name, allow_wildcard) {
  ok <- is.character(name) && length(name) == 1 && !is.na(name)
  if (ok) {
    for (s in pubsub_segments(name)) {
      if (s == "" || (grepl("*", s, fixed = TRUE) && (!allow_wildcard || s != "*"))) ok <- FALSE
    }
  }
  if (!ok) stop(errorCondition(sprintf("invalid topic or pattern '%s'", format(name)), class = "invalid_topic_error"))
}

#' An in-memory broker with topics, subscriptions, pull, ack and redelivery.
#'
#' Errors are conditions with classes `invalid_topic_error`,
#' `duplicate_subscription_error`, `unknown_subscription_error` and
#' `invalid_argument_error`.
#'
#' @examples
#' now <- 0
#' broker <- PubSubBroker$new(1000, clock = function() now)
#' broker$subscribe("billing", "orders.*")
#' id <- broker$publish("orders.created", "o-1")
#' broker$poll("billing", 10)[[1]]$attempt # 1
#' now <- 1000 # not acknowledged in time
#' broker$poll("billing", 10)[[1]]$attempt # 2
#' broker$ack("billing", id)               # TRUE
PubSubBroker <- R6::R6Class(
  "PubSubBroker",
  public = list(
    #' @description Create an empty broker.
    #' @param visibility_timeout_ms How long a delivered message stays
    #'   invisible before it is delivered again (>= 1).
    #' @param clock function() returning the current time in ms.
    initialize = function(visibility_timeout_ms, clock = function() 0) {
      if (!is.numeric(visibility_timeout_ms) || visibility_timeout_ms < 1) {
        stop(errorCondition("visibility_timeout_ms must be >= 1", class = "invalid_argument_error"))
      }
      private$timeout <- visibility_timeout_ms
      private$clock <- clock
    },

    #' @description Create a subscription with its own empty queue. Only
    #'   messages published afterwards are delivered to it.
    #' @param subscription Unique name.
    #' @param pattern Topic pattern; "*" matches one segment.
    #' @return NULL, invisibly.
    subscribe = function(subscription, pattern) {
      if (!is.character(subscription) || length(subscription) != 1 || trimws(subscription) == "") {
        stop(errorCondition("subscription name must not be blank", class = "invalid_argument_error"))
      }
      pubsub_validate(pattern, allow_wildcard = TRUE)
      if (!is.null(private$subs[[subscription]])) {
        stop(errorCondition(sprintf("subscription '%s' exists", subscription), class = "duplicate_subscription_error"))
      }
      private$subs[[subscription]] <- list(pattern = pattern, queue = list())
      invisible(NULL)
    },

    #' @description Remove a subscription and drop its queue.
    #' @param subscription Name.
    #' @return TRUE if it existed, else FALSE.
    unsubscribe = function(subscription) {
      found <- !is.null(private$subs[[subscription]])
      private$subs[[subscription]] <- NULL
      found
    },

    #' @description Publish a message. A copy goes to every matching
    #'   subscription; with none, the message is dropped.
    #' @param topic Topic, without "*".
    #' @param payload Payload string.
    #' @return The message id: "m1", "m2", ...
    publish = function(topic, payload) {
      pubsub_validate(topic, allow_wildcard = FALSE)
      private$next_id <- private$next_id + 1L
      id <- paste0("m", private$next_id)
      for (name in names(private$subs)) {
        if (topic_matches(private$subs[[name]]$pattern, topic)) {
          # A copy per subscription: acking in one queue must not remove the
          # message from another.
          q <- private$subs[[name]]$queue
          q[[length(q) + 1]] <- list(id = id, topic = topic, payload = payload, attempts = 0L, visible_at = -Inf)
          private$subs[[name]]$queue <- q
        }
      }
      id
    },

    #' @description Pull up to `max_messages` visible messages, oldest first.
    #'   Each becomes invisible until now + visibility timeout and its attempt
    #'   grows by one.
    #' @param subscription Name.
    #' @param max_messages At least 1.
    #' @return List of messages: list(id, topic, payload, attempt).
    poll = function(subscription, max_messages) {
      if (!is.numeric(max_messages) || max_messages < 1) {
        stop(errorCondition("max_messages must be >= 1", class = "invalid_argument_error"))
      }
      q <- private$queue_of(subscription)
      now <- private$clock()
      out <- list()
      # Publish order: a redelivered message comes before newer ones.
      for (i in seq_along(q)) {
        if (length(out) == max_messages) break
        if (q[[i]]$visible_at <= now) {
          q[[i]]$attempts <- q[[i]]$attempts + 1L
          q[[i]]$visible_at <- now + private$timeout
          out[[length(out) + 1]] <- list(id = q[[i]]$id, topic = q[[i]]$topic,
                                         payload = q[[i]]$payload, attempt = q[[i]]$attempts)
        }
      }
      private$subs[[subscription]]$queue <- q
      out
    },

    #' @description Acknowledge a delivered message, removing it.
    #' @param subscription Name.
    #' @param message_id Id returned by publish().
    #' @return TRUE if removed; FALSE for unknown, already acknowledged or
    #'   never delivered messages.
    ack = function(subscription, message_id) {
      q <- private$queue_of(subscription)
      for (i in seq_along(q)) {
        # Only a delivered message can be acked: acking one nobody has seen
        # would silently drop it.
        if (q[[i]]$id == message_id && q[[i]]$attempts >= 1) {
          q[[i]] <- NULL
          private$subs[[subscription]]$queue <- q
          return(TRUE)
        }
      }
      FALSE
    },

    #' @description Messages still in the queue (waiting or in flight).
    #' @param subscription Name.
    #' @return Integer.
    pending_count = function(subscription) length(private$queue_of(subscription))
  ),
  private = list(
    timeout = 1,
    clock = NULL,
    subs = list(),
    next_id = 0L,
    queue_of = function(subscription) {
      sub <- private$subs[[subscription]]
      if (is.null(sub)) {
        stop(errorCondition(sprintf("unknown subscription '%s'", subscription), class = "unknown_subscription_error"))
      }
      sub$queue
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Publish-Subscribe lesson: runs only when this file is executed.
#'
#' Fans messages out to per-subscription queues (with "*" wildcards), shows
#' acknowledgement, redelivery after the visibility timeout and topic validation.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/pubsub/pubsub.R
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

  cat("== Publish-Subscribe ==\n")
  now <- 0
  broker <- PubSubBroker$new(visibility_timeout_ms = 5000, clock = function() now)
  broker$subscribe("billing", "order.created")
  broker$subscribe("audit", "order.*")
  broker$publish("order.created", list(id = "o-1"))
  broker$publish("order.shipped", list(id = "o-1"))
  broker$publish("user.created", list(id = "u-1")) # nobody listens: dropped
  show("pending billing / audit", c(broker$pending_count("billing"), broker$pending_count("audit")))
  ids <- function(msgs) vapply(msgs, function(m) sprintf("%s %s #%d", m$id, m$topic, m$attempt), "")
  # Each subscription has its own queue: billing's ack does not affect audit.
  got <- broker$poll("billing", 10)
  show("poll('billing')", ids(got))
  show("ack('billing', m1)", broker$ack("billing", got[[1]]$id))
  audit <- broker$poll("audit", 10)
  show("poll('audit')", ids(audit))
  broker$ack("audit", audit[[1]]$id) # m2 is not acked
  show("poll('audit') again at t=0 (m2 still invisible)", ids(broker$poll("audit", 10)))
  now <- 5000
  show("t=5 s poll('audit') (redelivered)", ids(broker$poll("audit", 10)))
  show("topic_matches('order.*', 'order.created.v2')", topic_matches("order.*", "order.created.v2"))
  show("publish('order.*', ...)", attempt(broker$publish("order.*", list())))
  show("subscribe('audit', 'x') again", attempt(broker$subscribe("audit", "x")))
  show("poll('nobody', 1)", attempt(broker$poll("nobody", 1)))
})
