# Database per Service pattern: each service owns its data and other services
# reach it only through the owner's API, never by reading or writing its
# tables.
#
#   OrderService --reserve_credit / release_credit--> CustomerService
#        |                                                  |
#    orders (private)                            customers (private)
#
# OrderService keeps orders in its own private list and holds a reference to
# the customer *service*; CustomerService keeps customers and credit
# reservations in a private list that no other code can reach (R6 private
# fields). SharedDatabase / SharedDatabaseOrderService show what goes wrong
# when both services share one store.
#
# Errors are conditions with these classes (all also "service_error"):
#   unknown_customer_error, credit_limit_exceeded_error, unknown_order_error,
#   invalid_argument_error, invalid_state_error
#
# Author: Animesh Kumar Dubey

# Signal a service error of class `class`. Extra fields go on the condition.
dps_fail <- function(class, msg, ...) {
  stop(errorCondition(msg, ..., class = c(class, "service_error")))
}

# TRUE for a single, finite, whole number.
dps_is_whole <- function(x) {
  is.numeric(x) && length(x) == 1 && !is.na(x) && is.finite(x) && x == round(x)
}

#' Customer service: owns customers, credit limits and reservations.
#'
#' A reservation is keyed by order id, so a retried release cannot free the
#' same credit twice.
CustomerService <- R6::R6Class(
  "CustomerService",
  public = list(
    #' @description Add a customer. A limit of 0 is allowed.
    #' @param customer_id Customer id.
    #' @param credit_limit_cents Whole number >= 0.
    #' @return The service, invisibly.
    register_customer = function(customer_id, credit_limit_cents) {
      if (!dps_is_whole(credit_limit_cents) || credit_limit_cents < 0) {
        dps_fail("invalid_argument_error", "credit limit must be a whole number >= 0")
      }
      if (!is.null(private$customers[[customer_id]])) {
        dps_fail("invalid_argument_error", sprintf("customer %s already exists", customer_id))
      }
      private$customers[[customer_id]] <- list(limit = as.numeric(credit_limit_cents), reservations = numeric())
      invisible(self)
    },

    #' @description Credit still free: limit minus every reservation.
    #' @param customer_id Customer id.
    #' @return Number of cents.
    available_credit = function(customer_id) {
      row <- private$row(customer_id)
      row$limit - sum(row$reservations)
    },

    #' @description Reserve credit for an order. Reserving exactly the
    #'   available credit succeeds.
    #' @param customer_id Customer id.
    #' @param order_id Order id (the reservation's key).
    #' @param amount_cents Whole number > 0.
    #' @return The service, invisibly.
    reserve_credit = function(customer_id, order_id, amount_cents) {
      row <- private$row(customer_id)
      if (!dps_is_whole(amount_cents) || amount_cents <= 0) {
        dps_fail("invalid_argument_error", "amount must be a whole number > 0")
      }
      if (order_id %in% names(row$reservations)) {
        dps_fail("invalid_argument_error", sprintf("order %s already holds a reservation", order_id))
      }
      available <- row$limit - sum(row$reservations)
      if (amount_cents > available) {
        dps_fail("credit_limit_exceeded_error",
                 sprintf("customer %s: %s requested, %s available", customer_id, amount_cents, available),
                 customer_id = customer_id, requested = amount_cents, available = available)
      }
      private$customers[[customer_id]]$reservations[[order_id]] <- as.numeric(amount_cents)
      invisible(self)
    },

    #' @description Release an order's reservation. Idempotent.
    #' @param customer_id Customer id.
    #' @param order_id Order id.
    #' @return TRUE if a reservation was released, FALSE if there was none.
    release_credit = function(customer_id, order_id) {
      row <- private$row(customer_id)
      if (!order_id %in% names(row$reservations)) return(FALSE)
      private$customers[[customer_id]]$reservations <- row$reservations[names(row$reservations) != order_id]
      TRUE
    }
  ),
  private = list(
    customers = list(),
    row = function(customer_id) {
      row <- private$customers[[customer_id]]
      if (is.null(row)) dps_fail("unknown_customer_error", sprintf("unknown customer %s", customer_id))
      row
    }
  )
)

#' Order service: owns orders; asks the customer service for credit.
OrderService <- R6::R6Class(
  "OrderService",
  public = list(
    #' @description Create the service.
    #' @param customers A CustomerService (its API, not its data).
    initialize = function(customers) {
      private$customers <- customers
    },

    #' @description Place an order. Checks its own data first, then reserves
    #'   credit; only if that succeeds is the order stored.
    #' @param order_id Order id (must be new).
    #' @param customer_id Customer id.
    #' @param amount_cents Whole number > 0.
    #' @return The stored order: list(order_id, customer_id, amount_cents, status).
    place_order = function(order_id, customer_id, amount_cents) {
      if (!dps_is_whole(amount_cents) || amount_cents <= 0) {
        dps_fail("invalid_argument_error", "amount must be a whole number > 0")
      }
      if (!is.null(private$orders[[order_id]])) {
        dps_fail("invalid_argument_error", sprintf("order %s already exists", order_id))
      }
      private$customers$reserve_credit(customer_id, order_id, amount_cents) # errors propagate
      order <- list(order_id = order_id, customer_id = customer_id,
                    amount_cents = as.numeric(amount_cents), status = "PLACED")
      private$orders[[order_id]] <- order
      order
    },

    #' @description Cancel a PLACED order and release its credit.
    #' @param order_id Order id.
    #' @return The service, invisibly.
    cancel_order = function(order_id) {
      order <- private$orders[[order_id]]
      if (is.null(order)) dps_fail("unknown_order_error", sprintf("unknown order %s", order_id))
      if (order$status != "PLACED") {
        dps_fail("invalid_state_error", sprintf("order %s is %s", order_id, order$status))
      }
      private$customers$release_credit(order$customer_id, order_id)
      private$orders[[order_id]]$status <- "CANCELLED"
      invisible(self)
    },

    #' @description Status of an order.
    #' @param order_id Order id.
    #' @return "PLACED" or "CANCELLED".
    order_status = function(order_id) {
      order <- private$orders[[order_id]]
      if (is.null(order)) dps_fail("unknown_order_error", sprintf("unknown order %s", order_id))
      order$status
    },

    #' @description Read an order.
    #' @param order_id Order id.
    #' @return The order list, or NULL.
    get_order = function(order_id) private$orders[[order_id]]
  ),
  private = list(customers = NULL, orders = list())
)

# --- Anti-pattern, kept for comparison: two services sharing one database. ---

#' One store for every service: the thing Database per Service avoids. Its
#' tables are public fields on purpose. Customer rows are
#' list(credit_limit_cents, reserved_cents).
SharedDatabase <- R6::R6Class(
  "SharedDatabase",
  public = list(
    #' @field customers Customer id -> list(credit_limit_cents, reserved_cents).
    customers = list(),
    #' @field orders Order id -> amount.
    orders = list(),
    #' @description Whether more credit is reserved than the limit allows.
    #' @param customer_id Customer id.
    #' @return Logical.
    over_committed = function(customer_id) {
      row <- self$customers[[customer_id]]
      row$reserved_cents > row$credit_limit_cents
    }
  )
)

#' DO NOT COPY: an order service that reads the customer table directly. It
#' re-implements the credit rule from memory as "amount <= limit" and forgets
#' reservations that already exist, so two orders that each fit the limit are
#' both accepted.
SharedDatabaseOrderService <- R6::R6Class(
  "SharedDatabaseOrderService",
  public = list(
    #' @description Create the service.
    #' @param db SharedDatabase.
    initialize = function(db) private$db <- db,
    #' @description Place an order by writing the shared tables directly.
    #' @param order_id Order id.
    #' @param customer_id Customer id.
    #' @param amount_cents Amount.
    #' @return The service, invisibly.
    place_order = function(order_id, customer_id, amount_cents) {
      row <- private$db$customers[[customer_id]]
      if (amount_cents > row$credit_limit_cents) { # the copied, outdated rule
        dps_fail("credit_limit_exceeded_error", sprintf("order %s exceeds the limit", order_id))
      }
      private$db$customers[[customer_id]]$reserved_cents <- row$reserved_cents + amount_cents
      private$db$orders[[order_id]] <- amount_cents
      invisible(self)
    }
  ),
  private = list(db = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Database per Service lesson: runs only when this file is executed.
#'
#' Lets OrderService reserve credit only through CustomerService's API (each
#' owns its private store), then contrasts a shared database that over-commits.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/databaseperservice/databaseperservice.R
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

  cat("== Database per Service ==\n")
  customers <- CustomerService$new()
  customers$register_customer("c-1", credit_limit_cents = 10000)
  orders <- OrderService$new(customers)
  o <- orders$place_order("o-1", "c-1", 6000)
  show("place_order('o-1', 'c-1', 6000)", sprintf("%s %s", o$order_id, o$status))
  show("available_credit('c-1')", customers$available_credit("c-1"))
  # The rule lives with the data owner, so it cannot be bypassed.
  show("place_order('o-2', 'c-1', 5000)", attempt(orders$place_order("o-2", "c-1", 5000)))
  orders$cancel_order("o-1")
  show("cancel_order('o-1'): status / available credit", c(orders$order_status("o-1"), customers$available_credit("c-1")))
  show("cancel_order('o-1') again", attempt(orders$cancel_order("o-1")))
  show("place_order('o-3', 'c-9', 100)", attempt(orders$place_order("o-3", "c-9", 100)))
  # Anti-pattern: a second service with direct table access and a copied,
  # outdated rule (per-order instead of total) over-commits the customer.
  db <- SharedDatabase$new()
  db$customers[["c-1"]] <- list(credit_limit_cents = 10000, reserved_cents = 0)
  shared <- SharedDatabaseOrderService$new(db)
  shared$place_order("s-1", "c-1", 6000); shared$place_order("s-2", "c-1", 6000)
  show("shared DB: two 6000 orders on a 10000 limit, over_committed?", db$over_committed("c-1"))
})
