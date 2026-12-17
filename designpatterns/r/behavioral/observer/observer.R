# Observer pattern (publish/subscribe flavour): an in-process EventBus keeps,
# per topic, an ordered list of subscribers. publish() calls each subscriber's
# handler in subscription order. Publishers and subscribers never reference
# each other directly; they only share topic names.
#
# Invariants:
#   * a subscriber id appears at most once per topic (duplicates ignored);
#   * delivery order == subscription order;
#   * publish() iterates over a *snapshot* of the list, so a handler that
#     (un)subscribes during delivery cannot make the loop skip someone.
#
# Author: Animesh Kumar Dubey

#' In-process event bus.
#'
#' @examples
#' bus <- EventBus$new()
#' bus$subscribe("billing", "order.created", function(msg, topic) cat("bill", msg, "\n"))
#' bus$publish("order.created", "o1")
EventBus <- R6::R6Class(
  "EventBus",
  public = list(
    #' @description Create an empty bus.
    initialize = function() {
      # Environment of topic -> list(ids = character(), handlers = list()).
      private$topics <- new.env(parent = emptyenv())
    },

    #' @description Subscribe `subscriber` to `topic`.
    #' @param subscriber Subscriber id (string), used for de-duplication.
    #' @param topic Topic name.
    #' @param handler function(message, topic); default does nothing.
    #' @return TRUE if added, FALSE if it was already subscribed (invisibly).
    subscribe = function(subscriber, topic, handler = function(message, topic) NULL) {
      if (!is.function(handler)) stop("handler must be a function")
      entry <- private$entry(topic)
      if (subscriber %in% entry$ids) return(invisible(FALSE))
      entry$ids <- c(entry$ids, subscriber)
      entry$handlers[[subscriber]] <- handler
      assign(topic, entry, envir = private$topics)
      invisible(TRUE)
    },

    #' @description Remove a subscription; unknown subscribers are a no-op.
    #' @param subscriber Subscriber id.
    #' @param topic Topic name.
    #' @return TRUE if removed, FALSE otherwise (invisibly).
    unsubscribe = function(subscriber, topic) {
      entry <- private$entry(topic)
      if (!subscriber %in% entry$ids) return(invisible(FALSE))
      entry$ids <- setdiff(entry$ids, subscriber)
      entry$handlers[[subscriber]] <- NULL
      assign(topic, entry, envir = private$topics)
      invisible(TRUE)
    },

    #' @description Deliver `message` to every subscriber of `topic`.
    #'   A handler error propagates to the publisher (so an outbox relay can
    #'   see the failure and retry later); later subscribers are not called.
    #' @param topic Topic name.
    #' @param message Any R value.
    #' @return Character vector of subscriber ids that received it (invisibly).
    publish = function(topic, message) {
      snapshot <- private$entry(topic) # a copy: R lists are values
      for (id in snapshot$ids) snapshot$handlers[[id]](message, topic)
      invisible(snapshot$ids)
    },

    #' @description Current subscribers of a topic, in delivery order.
    #' @param topic Topic name.
    #' @return Character vector.
    subscribers = function(topic) private$entry(topic)$ids
  ),
  private = list(
    topics = NULL,
    # Copy of a topic's entry, or an empty one for unknown topics.
    entry = function(topic) {
      e <- private$topics[[topic]]
      if (is.null(e)) list(ids = character(), handlers = list()) else e
    }
  )
)
