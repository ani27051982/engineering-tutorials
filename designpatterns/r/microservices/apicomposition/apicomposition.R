# API Composition pattern: answer one query by calling several services and
# joining their results in memory.
#
# GET /orders/{order_id} is composed from three downstream services:
#   user            users$get_user(user_id)            required
#   order           orders$get_order(order_id)         required
#   recommendations recommendations$recommend(user_id) optional
#
# Two rules make a composer predictable:
#   * Every part is called exactly once, in registration order, whatever
#     happened to the others. In production the calls are a parallel fan-out
#     (all requests in flight at once, so the latency is the slowest call, not
#     the sum). This version runs them one after another so tests are
#     deterministic, with the same semantics: failures are judged only after
#     every call has returned.
#   * Required vs optional. A failed required part fails the request with a
#     `composition_error` naming the first failed required part. A failed
#     optional part gives a partial result: it is absent from `values` and
#     listed in `errors`.
#
# Behaviour matches fixtures/regression/apicomposition.json.
#
# Author: Animesh Kumar Dubey

#' Generic composer: register parts, then compose them.
#'
#' @examples
#' composer <- ApiComposer$new()
#' composer$add_part("user", TRUE, function() list(id = "u-1", name = "Ada"))
#' composer$add_part("recs", FALSE, function() stop("down"))
#' result <- composer$compose() # result$errors[[1]]$part == "recs"
ApiComposer <- R6::R6Class(
  "ApiComposer",
  public = list(
    #' @description Add a part.
    #' @param name Unique part name.
    #' @param required Whether a failure fails the whole composition.
    #' @param fetch function() calling one downstream service; an error is a
    #'   failure.
    #' @return The composer, invisibly. A duplicate name errors with class
    #'   `duplicate_part_error`.
    add_part = function(name, required, fetch) {
      if (name %in% vapply(private$parts, function(p) p$name, character(1))) {
        stop(errorCondition(sprintf("duplicate part '%s'", name), class = "duplicate_part_error"))
      }
      private$parts[[length(private$parts) + 1]] <- list(name = name, required = required, fetch = fetch)
      invisible(self)
    },

    #' @description Call every part once, in order, then judge the failures.
    #' @return list(values = named list by part (failed optional parts
    #'   absent), errors = list of list(part, message) in part order). Errors
    #'   with class `composition_error` (field `part`) when a required part
    #'   failed.
    compose = function() {
      values <- list()
      failed <- list()
      for (p in private$parts) {
        # No early exit: a parallel fan-out has already sent every request by
        # the time the first one fails.
        outcome <- tryCatch(list(ok = TRUE, value = p$fetch()),
                            error = function(e) list(ok = FALSE, message = conditionMessage(e)))
        if (outcome$ok) {
          values[p$name] <- list(outcome$value) # list(): a NULL value is kept, not dropped
        } else {
          failed[[length(failed) + 1]] <- list(part = p$name, required = p$required, message = outcome$message)
        }
      }
      for (f in failed) {
        if (isTRUE(f$required)) {
          stop(errorCondition(sprintf("required part '%s' failed: %s", f$part, f$message),
                              class = "composition_error", part = f$part))
        }
      }
      list(values = values, errors = lapply(failed, function(f) list(part = f$part, message = f$message)))
    }
  ),
  private = list(parts = list())
)

#' The order-details endpoint: user (required) + order (required) +
#' recommendations (optional).
#'
#' Downstream services are anything with the right function members, for
#' example `list(get_user = function(user_id) list(id = user_id, name = "Ada"))`.
#' A user is list(id, name); an order is list(id, user_id, items) with items a
#' list of list(sku, quantity, unit_price_cents); recommendations are a
#' character vector of skus.
OrderDetailsComposer <- R6::R6Class(
  "OrderDetailsComposer",
  public = list(
    #' @description Wire the three downstream services.
    #' @param users Has get_user(user_id).
    #' @param orders Has get_order(order_id).
    #' @param recommendations Has recommend(user_id).
    initialize = function(users, orders, recommendations) {
      private$users <- users
      private$orders <- orders
      private$recommendations <- recommendations
    },

    #' @description Compose the details of an order. The three calls are
    #'   independent (each needs only the request's ids), which is what makes
    #'   a parallel fan-out possible.
    #' @param user_id The signed-in user.
    #' @param order_id The order to show.
    #' @return list(order_id, user_name, items, total_cents, item_count,
    #'   recommendations, errors). `recommendations` is NULL when that optional
    #'   part failed (and `errors` names it); character(0) is a success.
    #'   Errors with `composition_error` when the user or order call failed or
    #'   the order belongs to another user.
    get_order_details = function(user_id, order_id) {
      composer <- ApiComposer$new()
      composer$add_part("user", TRUE, function() private$users$get_user(user_id))
      composer$add_part("order", TRUE, function() private$own_order(user_id, order_id))
      composer$add_part("recommendations", FALSE, function() private$recommendations$recommend(user_id))
      composed <- composer$compose()
      items <- composed$values$order$items
      # Doubles, not integers: cents add up past .Machine$integer.max quickly.
      quantities <- vapply(items, function(l) as.numeric(l$quantity), numeric(1))
      prices <- vapply(items, function(l) as.numeric(l$unit_price_cents), numeric(1))
      # Test membership, not is.null(): a service may answer NULL for "no
      # recommendations", which is a success and must not look like a failure.
      recs_ok <- "recommendations" %in% names(composed$values)
      list(
        order_id = order_id,
        user_name = composed$values$user$name,
        items = items,
        total_cents = sum(quantities * prices),
        item_count = sum(quantities),
        recommendations = if (recs_ok) as.character(unlist(composed$values$recommendations)) else NULL,
        errors = vapply(composed$errors, function(f) f$part, character(1))
      )
    }
  ),
  private = list(
    users = NULL,
    orders = NULL,
    recommendations = NULL,
    # Order ids can be guessed, so being signed in is not enough. The answer is
    # the same as for an unknown order: it must not confirm that the id exists.
    own_order = function(user_id, order_id) {
      order <- private$orders$get_order(order_id)
      if (!identical(order$user_id, user_id)) stop(sprintf("no order %s", order_id))
      order
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the API Composition lesson: runs only when this file is executed.
#'
#' Builds one order-details response from three services with
#' OrderDetailsComposer: required parts must succeed, an optional part may fail
#' and is reported in `errors` instead.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/apicomposition/apicomposition.R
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

  cat("== API Composition ==\n")
  users <- list(get_user = function(id) if (id == "u-1") list(name = "Asha") else stop(sprintf("no user %s", id)))
  orders <- list(get_order = function(id) list(user_id = "u-1", items = list(
    list(sku = "pen", quantity = 3, unit_price_cents = 250),
    list(sku = "pad", quantity = 1, unit_price_cents = 900))))
  recs_up <- TRUE
  recommendations <- list(recommend = function(id) if (recs_up) c("ink", "eraser") else stop("recs timeout"))
  composer <- OrderDetailsComposer$new(users, orders, recommendations)
  d <- composer$get_order_details("u-1", "o-7")
  show("get_order_details('u-1', 'o-7'): user / items / total cents",
       list(d$user_name, d$item_count, d$total_cents))
  show("recommendations / errors", list(paste(d$recommendations, collapse = " "), length(d$errors)))
  # The optional part fails: the page still renders, minus recommendations.
  recs_up <- FALSE
  d <- composer$get_order_details("u-1", "o-7")
  show("recommendations down: total / recommendations NULL? / errors", list(d$total_cents, is.null(d$recommendations), d$errors))
  # A required part fails: the whole composition fails.
  show("get_order_details('u-9', 'o-7')", attempt(composer$get_order_details("u-9", "o-7")))
  # The generic ApiComposer underneath, used directly.
  generic <- ApiComposer$new()
  generic$add_part("a", TRUE, function() 1)$add_part("b", FALSE, function() NULL)
  show("ApiComposer: part 'b' returning NULL is kept", "b" %in% names(generic$compose()$values))
  show("add_part('a', ...) twice", attempt(generic$add_part("a", TRUE, function() 2)))
})
