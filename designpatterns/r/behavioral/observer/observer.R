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

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Observer lesson: runs only when this file is executed.
#'
#' Subscribes handlers to topics on an EventBus, publishes events, shows that
#' duplicates are ignored and that a handler may unsubscribe during delivery.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/observer/observer.R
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

  cat("== Observer ==\n")
  bus <- EventBus$new()
  log <- character()
  # Each handler appends to the shared log, so delivery order is visible.
  note <- function(who) function(message, topic) log <<- c(log, sprintf("%s got %s:%s", who, topic, message))
  bus$subscribe("email", "order.placed", note("email"))
  bus$subscribe("audit", "order.placed", note("audit"))
  show("subscribe('email') again (duplicate)", bus$subscribe("email", "order.placed", note("email")))
  show("subscribers('order.placed')", bus$subscribers("order.placed"))
  bus$publish("order.placed", "ord-1")
  show("publish('order.placed', 'ord-1')", log)
  # A one-shot handler removes itself while publish() is looping; the loop
  # runs over a snapshot, so "audit" (subscribed after it) still gets the event.
  log <- character()
  bus2 <- EventBus$new()
  bus2$subscribe("once", "tick", function(message, topic) {
    log <<- c(log, "once")
    bus2$unsubscribe("once", "tick")
  })
  bus2$subscribe("audit", "tick", note("audit"))
  bus2$publish("tick", "1"); bus2$publish("tick", "2")
  show("one-shot handler, publish twice", log)
  show("publish('nobody.listens', 'x') delivered to", length(bus$publish("nobody.listens", "x")))
  show("unsubscribe('ghost', 'order.placed')", bus$unsubscribe("ghost", "order.placed"))
  show("subscribe('x', 't', handler = 'not a function')", attempt(bus$subscribe("x", "t", "not a function")))
})
