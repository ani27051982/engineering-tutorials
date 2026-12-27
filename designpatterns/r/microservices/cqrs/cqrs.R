# CQRS (Command Query Responsibility Segregation): the model that accepts
# changes is not the model that answers queries.
#
#   command --> CatalogWriteModel --events--> CatalogProjector --> ProductListView <-- query
#
# CatalogWriteModel validates commands and records each accepted change as an
# event (a list with `type` and a 1-based `position`). CatalogProjector applies
# those events to ProductListView, a read model shaped for one query: the
# products of a category with price and an in-stock flag. The read side changes
# only when project() runs, so it can be stale (eventually consistent).
#
# A refused command signals a `command_rejected_error` and records nothing.
#
# Author: Animesh Kumar Dubey

cqrs_reject <- function(msg) stop(errorCondition(msg, class = "command_rejected_error"))

cqrs_is_whole <- function(x) {
  is.numeric(x) && length(x) == 1 && !is.na(x) && is.finite(x) && x == round(x)
}

# Plain string (C locale) order: sort() would use the locale's collation.
cqrs_sorted <- function(x) sort(as.character(x), method = "radix")

#' Write model: validates commands and appends events to its own log.
CatalogWriteModel <- R6::R6Class(
  "CatalogWriteModel",
  public = list(
    #' @description Add a product (stock starts at 0).
    #' @param sku Product id (new, non-empty).
    #' @param name Display name (non-empty).
    #' @param category Category (non-empty).
    #' @param price_cents Whole number > 0.
    #' @return The model, invisibly.
    create_product = function(sku, name, category, price_cents) {
      if (!nzchar(sku) || !nzchar(name) || !nzchar(category)) cqrs_reject("sku, name and category are required")
      private$check_price(price_cents)
      if (!is.null(private$products[[sku]])) cqrs_reject(sprintf("product %s already exists", sku))
      private$products[[sku]] <- list(quantity = 0)
      private$record(list(type = "ProductCreated", sku = sku, name = name, category = category,
                          price_cents = as.numeric(price_cents)))
    },

    #' @description Set a product's price (the same price is accepted too).
    #' @param sku Product id.
    #' @param price_cents Whole number > 0.
    #' @return The model, invisibly.
    change_price = function(sku, price_cents) {
      private$known(sku)
      private$check_price(price_cents)
      private$record(list(type = "PriceChanged", sku = sku, price_cents = as.numeric(price_cents)))
    },

    #' @description Change the stock by `delta`; it may not go below 0.
    #' @param sku Product id.
    #' @param delta Non-zero whole number.
    #' @return The model, invisibly.
    adjust_stock = function(sku, delta) {
      private$known(sku)
      if (!cqrs_is_whole(delta) || delta == 0) cqrs_reject("delta must be a non-zero whole number")
      quantity <- private$products[[sku]]$quantity + delta
      if (quantity < 0) cqrs_reject(sprintf("stock of %s would go below 0", sku))
      private$products[[sku]]$quantity <- quantity
      private$record(list(type = "StockAdjusted", sku = sku, delta = as.numeric(delta), quantity = quantity))
    },

    #' @description Events with a position greater than `position`, in order.
    #' @param position Last position already seen (0 for all).
    #' @return List of events.
    events_after = function(position) {
      if (position >= length(private$events)) return(list())
      private$events[seq.int(position + 1, length(private$events))]
    },

    #' @description Position of the newest event (0 if none).
    #' @return Integer.
    last_position = function() length(private$events)
  ),
  private = list(
    products = list(), # sku -> list(quantity): only what the rules need
    events = list(),
    record = function(event) {
      event$position <- length(private$events) + 1L
      private$events[[event$position]] <- event
      invisible(self)
    },
    known = function(sku) {
      if (is.null(private$products[[sku]])) cqrs_reject(sprintf("unknown product %s", sku))
    },
    check_price = function(price_cents) {
      if (!cqrs_is_whole(price_cents) || price_cents <= 0) cqrs_reject("price must be a whole number > 0")
    }
  )
)

#' Read model: rows grouped by category, updated only by events.
ProductListView <- R6::R6Class(
  "ProductListView",
  public = list(
    #' @description Apply one event and move the checkpoint to its position.
    #' @param event A CatalogWriteModel event.
    #' @return The view, invisibly.
    apply = function(event) {
      sku <- event$sku
      if (event$type == "ProductCreated") {
        private$category_of[[sku]] <- event$category
        private$rows[[event$category]][[sku]] <- list(
          sku = sku, name = event$name, price_cents = event$price_cents, in_stock = FALSE)
      } else if (event$type == "PriceChanged") {
        private$rows[[private$category_of[[sku]]]][[sku]]$price_cents <- event$price_cents
      } else if (event$type == "StockAdjusted") {
        private$rows[[private$category_of[[sku]]]][[sku]]$in_stock <- event$quantity > 0
      }
      private$position <- event$position
      invisible(self)
    },

    #' @description Rows of a category, sorted by sku.
    #' @param category Category.
    #' @return List of list(sku, name, price_cents, in_stock); empty if unknown.
    list_category = function(category) {
      rows <- private$rows[[category]]
      if (is.null(rows)) return(list())
      unname(rows[cqrs_sorted(names(rows))])
    },

    #' @description Categories with at least one row, sorted.
    #' @return Character vector.
    categories = function() cqrs_sorted(names(private$rows)),

    #' @description Position of the last applied event.
    #' @return Integer.
    checkpoint = function() private$position
  ),
  private = list(rows = list(), category_of = list(), position = 0L)
)

#' Projector: moves events from the write model to the view.
CatalogProjector <- R6::R6Class(
  "CatalogProjector",
  public = list(
    #' @description Create a projector.
    #' @param write_model CatalogWriteModel.
    #' @param view ProductListView.
    initialize = function(write_model, view) {
      private$write_model <- write_model
      private$view <- view
    },
    #' @description Apply every event after the view's checkpoint.
    #' @return Number of events applied.
    project = function() {
      events <- private$write_model$events_after(private$view$checkpoint())
      for (event in events) private$view$apply(event)
      length(events)
    },
    #' @description Events the view has not applied yet.
    #' @return Integer.
    lag = function() private$write_model$last_position() - private$view$checkpoint()
  ),
  private = list(write_model = NULL, view = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the CQRS lesson: runs only when this file is executed.
#'
#' Sends commands to the CatalogWriteModel, projects its events into a
#' denormalised ProductListView, and shows projection lag and a rejected command.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/cqrs/cqrs.R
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

  cat("== CQRS ==\n")
  write <- CatalogWriteModel$new()
  view <- ProductListView$new()
  projector <- CatalogProjector$new(write, view)
  write$create_product("pen-1", "Gel pen", "stationery", 250)
  write$create_product("nb-1", "Notebook", "stationery", 450)
  write$create_product("mug-1", "Mug", "kitchen", 900)
  write$adjust_stock("pen-1", 20)
  # The read side is eventually consistent: it sees nothing until projected.
  show("lag() before projecting", projector$lag())
  show("project() applied events", projector$project())
  rows <- function(category) vapply(view$list_category(category), function(r)
    sprintf("%s %s %d %s", r$sku, r$name, r$price_cents, if (r$in_stock) "in-stock" else "sold-out"), "")
  show("view$categories()", view$categories())
  show("list_category('stationery')", rows("stationery"))
  write$change_price("nb-1", 399)
  show("change_price('nb-1', 399); lag()", projector$lag())
  projector$project()
  show("after project(): list_category('stationery')", rows("stationery"))
  show("list_category('garden') (unknown)", length(view$list_category("garden")))
  show("adjust_stock('mug-1', -1)", attempt(write$adjust_stock("mug-1", -1)))
  show("create_product('pen-1', ...) again", attempt(write$create_product("pen-1", "Pen", "stationery", 100)))
})
