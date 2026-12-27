# Facade pattern: one simple entry point (OrderFacade$place_order) over three
# subsystems that each have their own API and failure modes. The facade knows
# the right call order and how to undo earlier steps when a later one fails,
# so callers do not have to.
#
# Subsystems: Inventory (stock), PaymentGateway (money), ShippingService.
#
# Author: Animesh Kumar Dubey

#' Inventory subsystem: tracks stock per SKU.
Inventory <- R6::R6Class(
  "Inventory",
  public = list(
    #' @description Create an inventory.
    #' @param stock Named list or vector of SKU -> quantity.
    initialize = function(stock = list()) {
      private$stock <- as.list(stock)
    },
    #' @description Units available for a SKU (0 when unknown).
    #' @param sku SKU string.
    #' @return Integer.
    available = function(sku) {
      if (is.null(private$stock[[sku]])) 0L else as.integer(private$stock[[sku]])
    },
    #' @description Take units out of stock.
    #' @param sku SKU.
    #' @param qty Positive whole number.
    #' @return The inventory, invisibly. Errors with class
    #'   `out_of_stock_error` when not enough units are available.
    reserve = function(sku, qty) {
      check_positive_whole(qty, "qty")
      if (self$available(sku) < qty) {
        stop(errorCondition(sprintf("only %d of %s in stock", self$available(sku), sku),
                            class = "out_of_stock_error"))
      }
      private$stock[[sku]] <- self$available(sku) - qty
      invisible(self)
    },
    #' @description Put units back (compensation for reserve()).
    #' @param sku SKU.
    #' @param qty Positive whole number.
    #' @return The inventory, invisibly.
    release = function(sku, qty) {
      check_positive_whole(qty, "qty")
      private$stock[[sku]] <- self$available(sku) + qty
      invisible(self)
    }
  ),
  private = list(stock = NULL)
)

#' Payment subsystem: charges and refunds, with an injectable decline list.
PaymentGateway <- R6::R6Class(
  "PaymentGateway",
  public = list(
    #' @description Create a gateway.
    #' @param declined_customers Customers whose cards are declined.
    initialize = function(declined_customers = character()) {
      private$declined <- declined_customers
    },
    #' @description Charge a customer.
    #' @param customer Customer id.
    #' @param amount_cents Positive whole number of cents.
    #' @return Payment id such as "pay-1". Errors with class
    #'   `payment_declined_error` for declined customers.
    charge = function(customer, amount_cents) {
      check_positive_whole(amount_cents, "amount_cents")
      if (customer %in% private$declined) {
        stop(errorCondition(sprintf("card declined for %s", customer), class = "payment_declined_error"))
      }
      private$counter <- private$counter + 1L
      id <- paste0("pay-", private$counter)
      private$payments[[id]] <- list(customer = customer, amount_cents = amount_cents, refunded = FALSE)
      id
    },
    #' @description Refund a previous charge (compensation for charge()).
    #' @param payment_id Id returned by charge().
    #' @return The gateway, invisibly.
    refund = function(payment_id) {
      if (is.null(private$payments[[payment_id]])) stop(sprintf("unknown payment '%s'", payment_id))
      private$payments[[payment_id]]$refunded <- TRUE
      invisible(self)
    },
    #' @description Look up a payment record.
    #' @param payment_id Payment id.
    #' @return List with customer, amount_cents, refunded; NULL if unknown.
    payment = function(payment_id) private$payments[[payment_id]],
    #' @description Toggle whether a customer is declined (for tests/demos).
    #' @param customer Customer id.
    #' @param declined TRUE to decline future charges.
    #' @return The gateway, invisibly.
    set_declined = function(customer, declined = TRUE) {
      private$declined <- if (declined) union(private$declined, customer) else setdiff(private$declined, customer)
      invisible(self)
    }
  ),
  private = list(declined = NULL, counter = 0L, payments = list())
)

#' Shipping subsystem: creates shipments; can be switched offline.
ShippingService <- R6::R6Class(
  "ShippingService",
  public = list(
    #' @description Create the service.
    #' @param online FALSE makes ship() fail (to demo rollback).
    initialize = function(online = TRUE) private$online <- online,
    #' @description Create a shipment.
    #' @param order_id Order id.
    #' @param address Non-empty delivery address.
    #' @return Tracking id such as "trk-1".
    ship = function(order_id, address) {
      if (!private$online) stop(errorCondition("shipping service unavailable", class = "shipping_error"))
      if (!is.character(address) || length(address) != 1 || is.na(address) || !nzchar(trimws(address))) {
        stop(errorCondition("address is required", class = "shipping_error"))
      }
      private$counter <- private$counter + 1L
      id <- paste0("trk-", private$counter)
      private$shipments[[id]] <- order_id
      id
    },
    #' @description Cancel a shipment (compensation for ship()).
    #' @param tracking_id Tracking id.
    #' @return The service, invisibly.
    cancel = function(tracking_id) {
      private$shipments[[tracking_id]] <- NULL
      invisible(self)
    },
    #' @description Number of active shipments.
    #' @return Integer.
    shipment_count = function() length(private$shipments),
    #' @description Bring the service on/offline.
    #' @param online Logical.
    #' @return The service, invisibly.
    set_online = function(online) {
      private$online <- online
      invisible(self)
    }
  ),
  private = list(online = TRUE, counter = 0L, shipments = list())
)

#' Stop unless x is a single positive whole number that a double holds exactly.
#'
#' @param x Value to check.
#' @param what Name used in the error message.
#' @return NULL, invisibly.
check_positive_whole <- function(x, what) {
  if (!is.numeric(x) || length(x) != 1 || is.na(x) || x <= 0 || x != floor(x) || x > 2^53 - 1) {
    stop(sprintf("%s must be a positive whole number up to 2^53 - 1", what))
  }
  invisible(NULL)
}

#' The facade: place an order with one call.
#'
#' Business failures (out of stock, declined card, shipping down) are
#' returned as `status = "REJECTED"` with a `reason`, after undoing any
#' earlier steps, because they are expected outcomes, not bugs. Invalid
#' arguments still stop().
OrderFacade <- R6::R6Class(
  "OrderFacade",
  public = list(
    #' @description Wire the facade to its subsystems.
    #' @param inventory Inventory.
    #' @param payments PaymentGateway.
    #' @param shipping ShippingService.
    initialize = function(inventory, payments, shipping) {
      private$inventory <- inventory
      private$payments <- payments
      private$shipping <- shipping
    },
    #' @description Reserve stock, charge, ship; roll back on failure.
    #' @param customer Customer id.
    #' @param sku SKU.
    #' @param qty Units.
    #' @param unit_price_cents Price per unit in cents.
    #' @param address Delivery address.
    #' @return List: status ("PLACED"/"REJECTED"), order_id, and either
    #'   payment_id + tracking_id or reason.
    place_order = function(customer, sku, qty, unit_price_cents, address) {
      check_positive_whole(qty, "qty")
      check_positive_whole(unit_price_cents, "unit_price_cents")
      private$counter <- private$counter + 1L
      order_id <- paste0("ord-", private$counter)
      reject <- function(reason) list(status = "REJECTED", order_id = order_id, reason = reason)

      reserved <- tryCatch({
        private$inventory$reserve(sku, qty)
        TRUE
      }, out_of_stock_error = function(e) FALSE)
      if (!reserved) return(reject("out_of_stock"))

      # A subsystem can also fail in a way nobody planned for: undo that too,
      # then let the caller see the error.
      payment_id <- tryCatch(
        private$payments$charge(customer, qty * unit_price_cents),
        payment_declined_error = function(e) NULL,
        error = function(e) {
          private$inventory$release(sku, qty)
          stop(e)
        }
      )
      if (is.null(payment_id)) {
        private$inventory$release(sku, qty) # undo step 1
        return(reject("payment_declined"))
      }

      # Undo step 2, then step 1. A refund can fail too: the stock must come back
      # even then, and the caller must hear that the customer is still charged.
      undo_charge <- function(why) {
        tryCatch(
          private$payments$refund(payment_id),
          error = function(e) {
            stop(sprintf("refund of %s failed (%s) after: %s", payment_id, conditionMessage(e), why))
          },
          finally = private$inventory$release(sku, qty)
        )
      }
      tracking_id <- tryCatch(
        private$shipping$ship(order_id, address),
        shipping_error = function(e) NULL,
        error = function(e) {
          undo_charge(conditionMessage(e))
          stop(e)
        }
      )
      if (is.null(tracking_id)) {
        undo_charge("shipping failed")
        return(reject("shipping_failed"))
      }
      list(status = "PLACED", order_id = order_id, payment_id = payment_id, tracking_id = tracking_id)
    }
  ),
  private = list(inventory = NULL, payments = NULL, shipping = NULL, counter = 0L)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Facade lesson: runs only when this file is executed.
#'
#' Places orders through OrderFacade$place_order() and shows how the facade
#' undoes earlier steps when stock, payment or shipping fails.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript structural/facade/facade.R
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

  cat("== Facade ==\n")
  inventory <- Inventory$new(list(book = 3))
  payments <- PaymentGateway$new(declined_customers = "mallory")
  shipping <- ShippingService$new()
  shop <- OrderFacade$new(inventory, payments, shipping)
  fmt <- function(r) paste(names(r), unlist(r), sep = "=", collapse = " ")
  show("place_order('alice', 'book', 2, 1500, '1 Main St')", fmt(shop$place_order("alice", "book", 2, 1500, "1 Main St")))
  show("stock left", inventory$available("book"))
  show("place_order('bob', 'book', 5, ...)", fmt(shop$place_order("bob", "book", 5, 1500, "2 Side St")))
  # A declined card: the facade releases the stock it had reserved.
  show("place_order('mallory', 'book', 1, ...)", fmt(shop$place_order("mallory", "book", 1, 1500, "3 Elm St")))
  show("stock after declined payment (released)", inventory$available("book"))
  # Shipping down: payment is refunded and stock released, in reverse order.
  shipping$set_online(FALSE)
  show("shipping offline; place_order('carol', 'book', 1, ...)", fmt(shop$place_order("carol", "book", 1, 1500, "4 Oak St")))
  show("stock / pay-2 refunded?", list(inventory$available("book"), payments$payment("pay-2")$refunded))
  show("place_order('dave', 'book', 0, ...)", attempt(shop$place_order("dave", "book", 0, 1500, "x")))
})
