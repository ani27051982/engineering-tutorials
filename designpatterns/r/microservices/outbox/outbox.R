# Transactional Outbox pattern: when a service changes its data AND must tell
# other services about it, writing to the database and publishing to a broker
# are two separate systems -- one can succeed while the other fails. Instead,
# the event is written to an "outbox" table in the SAME local transaction as
# the business data. A separate relay later reads pending outbox rows,
# publishes them in order and marks them sent.
#
# Delivery is therefore at-least-once (the relay may publish and then crash
# before marking the row sent), so consumers must be idempotent: they remember
# processed event ids and ignore duplicates.
#
# Components:
#   OutboxStore          in-memory "database" with an atomic transaction()
#   OutboxRelay          publishes pending events in order, marks them sent
#   IdempotentConsumer   de-duplicates by event id
#
# Author: Animesh Kumar Dubey

#' In-memory store with two tables (orders, outbox) and atomic transactions.
#'
#' Atomicity is implemented with snapshots: R lists are copied on write, so
#' saving the old lists before the transaction and putting them back on error
#' is cheap and restores BOTH tables together.
OutboxStore <- R6::R6Class(
  "OutboxStore",
  public = list(
    #' @description Run `fn(store)` atomically: if it errors, every write it
    #'   made (orders, outbox, id counter) is rolled back and the error is
    #'   re-raised.
    #' @param fn function(store).
    #' @return Whatever `fn` returns.
    transaction = function(fn) {
      snapshot <- list(orders = private$orders, outbox = private$outbox, seq = private$seq)
      tryCatch(fn(self), error = function(e) {
        private$orders <- snapshot$orders
        private$outbox <- snapshot$outbox
        private$seq <- snapshot$seq
        stop(e)
      })
    },

    #' @description Save an order and append its "order.created" event in one
    #'   transaction.
    #' @param order_id Order id.
    #' @param order List of order fields.
    #' @param topic Event topic.
    #' @return The new event id (string).
    save_order_with_event = function(order_id, order, topic = "order.created") {
      self$transaction(function(store) {
        store$write_order(order_id, order)
        store$append_event(topic, c(list(order_id = order_id), order))
      })
    },

    #' @description Low-level write to the orders table (use inside a
    #'   transaction).
    #' @param order_id Order id.
    #' @param order List of fields.
    #' @return The store, invisibly. An id that is already saved fails with
    #'   `duplicate_order_error`.
    write_order = function(order_id, order) {
      private$maybe_fail("orders")
      if (!is.null(private$orders[[order_id]])) {
        stop(errorCondition(sprintf("order '%s' already exists", order_id), class = "duplicate_order_error"))
      }
      private$orders[[order_id]] <- order
      invisible(self)
    },

    #' @description Low-level append to the outbox (use inside a transaction).
    #' @param topic Event topic.
    #' @param payload List payload.
    #' @return The new event id, e.g. "evt-1".
    append_event = function(topic, payload) {
      private$maybe_fail("outbox")
      private$seq <- private$seq + 1L
      id <- paste0("evt-", private$seq)
      private$outbox[[length(private$outbox) + 1]] <-
        list(id = id, seq = private$seq, topic = topic, payload = payload, status = "PENDING")
      id
    },

    #' @description Make the next write to a table fail (fault injection for
    #'   tests and demos).
    #' @param table "orders" or "outbox".
    #' @return The store, invisibly.
    fail_next_write = function(table) {
      private$failing <- c(private$failing, match.arg(table, c("orders", "outbox")))
      invisible(self)
    },

    #' @description Pending events, oldest first.
    #' @return List of event lists.
    pending_events = function() Filter(function(e) e$status == "PENDING", private$outbox),

    #' @description Mark an event as sent.
    #' @param event_id Event id.
    #' @return The store, invisibly.
    mark_sent = function(event_id) {
      for (i in seq_along(private$outbox)) {
        if (private$outbox[[i]]$id == event_id) private$outbox[[i]]$status <- "SENT"
      }
      invisible(self)
    },

    #' @description Read an order.
    #' @param order_id Order id.
    #' @return The order list or NULL.
    get_order = function(order_id) private$orders[[order_id]],

    #' @description Number of orders stored.
    #' @return Integer.
    order_count = function() length(private$orders),

    #' @description All outbox rows (any status), oldest first.
    #' @return List of events.
    all_events = function() private$outbox
  ),
  private = list(
    orders = list(),
    outbox = list(),
    seq = 0L,
    failing = character(),
    # Fault injection: consume one pending failure for `table`, if any.
    maybe_fail = function(table) {
      if (table %in% private$failing) {
        private$failing <- private$failing[-match(table, private$failing)]
        stop(errorCondition(sprintf("simulated write failure on '%s'", table), class = "store_write_error"))
      }
    }
  )
)

#' Relay: moves pending outbox events to a publisher, in order.
#'
#' If a publish fails, the relay STOPS for this run and leaves that event and
#' all later ones pending. Skipping ahead would deliver events out of order
#' (e.g. "order.cancelled" before "order.created").
OutboxRelay <- R6::R6Class(
  "OutboxRelay",
  public = list(
    #' @description Create a relay.
    #' @param store OutboxStore.
    #' @param publish function(event); an error means "not delivered".
    initialize = function(store, publish) {
      private$store <- store
      private$publish <- publish
    },
    #' @description Publish everything pending, oldest first.
    #' @return List: `published` (count), `failed` (logical), `error`.
    run_once = function() {
      published <- 0L
      for (event in private$store$pending_events()) {
        err <- tryCatch({
          private$publish(event)
          NULL
        }, error = function(e) e)
        if (!is.null(err)) return(list(published = published, failed = TRUE, error = err))
        private$store$mark_sent(event$id)
        published <- published + 1L
      }
      list(published = published, failed = FALSE, error = NULL)
    }
  ),
  private = list(store = NULL, publish = NULL)
)

#' Idempotent consumer: processes each event id at most once.
IdempotentConsumer <- R6::R6Class(
  "IdempotentConsumer",
  public = list(
    #' @description Create a consumer.
    #' @param handler function(event) doing the real work.
    initialize = function(handler = function(event) NULL) {
      private$handler <- handler
      private$seen <- new.env(parent = emptyenv()) # O(1) id lookup
    },
    #' @description Handle an event unless its id was already processed.
    #'   The id is recorded only AFTER the handler succeeds, so a handler
    #'   failure lets the redelivered event be processed later.
    #' @param event List with an `id` field.
    #' @return TRUE if processed now, FALSE if it was a duplicate.
    handle = function(event) {
      if (exists(event$id, envir = private$seen, inherits = FALSE)) {
        private$duplicates <- private$duplicates + 1L
        return(FALSE)
      }
      private$handler(event)
      assign(event$id, TRUE, envir = private$seen)
      private$order <- c(private$order, event$id)
      TRUE
    },
    #' @description Processed ids in processing order.
    #' @return Character vector.
    processed_ids = function() private$order,
    #' @description How many duplicates were ignored.
    #' @return Integer.
    duplicate_count = function() private$duplicates
  ),
  private = list(handler = NULL, seen = NULL, order = character(), duplicates = 0L)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Outbox lesson: runs only when this file is executed.
#'
#' Saves an order and its event in one transaction, relays pending events to a
#' broker (including a failed publish and a re-run), and dedups at the consumer.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/outbox/outbox.R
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

  cat("== Outbox ==\n")
  store <- OutboxStore$new()
  store$save_order_with_event("ord-1", list(total_cents = 2500))
  store$save_order_with_event("ord-2", list(total_cents = 900))
  show("orders / pending events", c(store$order_count(), length(store$pending_events())))
  # A failed outbox write rolls the order back too: both or neither.
  store$fail_next_write("outbox")
  show("save ord-3 with a failing outbox write", attempt(store$save_order_with_event("ord-3", list(total_cents = 1))))
  show("ord-3 stored?", !is.null(store$get_order("ord-3")))
  received <- character()
  broker_up <- FALSE
  publish <- function(event) {
    if (!broker_up) stop("broker unreachable")
    received <<- c(received, event$id)
  }
  consumer <- IdempotentConsumer$new()
  relay <- OutboxRelay$new(store, publish)
  r <- relay$run_once()
  show("relay$run_once() with the broker down: published / failed", list(r$published, r$failed))
  broker_up <- TRUE
  r <- relay$run_once()
  show("relay$run_once() after recovery: published", r$published)
  show("relay$run_once() again: published (nothing pending)", relay$run_once()$published)
  # At-least-once delivery: the consumer may see an event twice and skips it.
  events <- store$all_events()
  show("consumer$handle(evt-1), handle(evt-2), handle(evt-1) again",
       c(consumer$handle(events[[1]]), consumer$handle(events[[2]]), consumer$handle(events[[1]])))
  show("processed_ids()", consumer$processed_ids())
  show("duplicate_count()", consumer$duplicate_count())
  show("fail_next_write('payments')", attempt(store$fail_next_write("payments")))
})
