# Strategy pattern: pick an algorithm (here a pricing rule) at run time and
# pass it to code that only knows the common signature
#     function(unit_price_cents, quantity) -> total_cents
#
# In R, functions are first-class values, so a strategy is simply a closure.
# No class hierarchy is needed: the "interface" is the function signature,
# and constructor functions (percentage_pricing(10)) capture parameters.
#
# Money is integer cents. We compute with doubles holding whole numbers
# rather than R's 32-bit integers, because integer arithmetic in R overflows
# to NA at about 21.4 million dollars (2^31 - 1 cents) with only a warning.
# Doubles hold every whole number exactly up to 2^53.
#
# Author: Animesh Kumar Dubey

#' Validate unit price and quantity shared by all strategies, and that every
#' step of the calculation stays exact.
#'
#' @param unit_price_cents Non-negative whole number.
#' @param quantity Non-negative whole number.
#' @return NULL, invisibly.
check_price_inputs <- function(unit_price_cents, quantity) {
  check_whole_number(unit_price_cents, "unit_price_cents")
  check_whole_number(quantity, "quantity")
  # Above 2^53 a double skips single cents. 100 is the largest factor a percentage uses.
  if (as.numeric(unit_price_cents) * quantity * 100 > 2^53 - 1) {
    stop(errorCondition("the total is too large to be exact", class = "invalid_price_error"))
  }
}

#' Stop with `invalid_price_error` unless x is a whole number >= minimum.
#'
#' @param x Value to check.
#' @param what Argument name for the message.
#' @param minimum Smallest allowed value.
#' @return NULL, invisibly.
check_whole_number <- function(x, what, minimum = 0) {
  if (!is.numeric(x) || length(x) != 1 || is.na(x) || x < minimum || x != floor(x)) {
    stop(errorCondition(sprintf("%s must be a whole number >= %s", what, minimum),
                        class = "invalid_price_error"))
  }
  invisible(NULL)
}

#' Regular pricing: unit price times quantity.
#'
#' @return A strategy function(unit_price_cents, quantity).
regular_pricing <- function() {
  function(unit_price_cents, quantity) {
    check_price_inputs(unit_price_cents, quantity)
    as.numeric(unit_price_cents) * quantity
  }
}

#' Percentage discount, rounded half up to the nearest cent.
#'
#' Uses integer maths `(base * (100 - p) + 50) %/% 100` so there is no
#' floating-point rounding surprise (round(2.5) is 2 in R: banker's rounding).
#'
#' @param percent Whole number 0..100.
#' @return A strategy function(unit_price_cents, quantity).
percentage_pricing <- function(percent) {
  if (!is.numeric(percent) || length(percent) != 1 || is.na(percent) ||
      percent < 0 || percent > 100 || percent != floor(percent)) {
    stop(errorCondition("percent must be a whole number between 0 and 100", class = "invalid_price_error"))
  }
  function(unit_price_cents, quantity) {
    check_price_inputs(unit_price_cents, quantity)
    base <- as.numeric(unit_price_cents) * quantity
    (base * (100 - percent) + 50) %/% 100
  }
}

#' Bulk pricing: from `threshold` units on, every unit is `discount_cents`
#' cheaper (never below zero).
#'
#' @param threshold Minimum quantity (whole number >= 1).
#' @param discount_cents Discount per unit in cents (whole number >= 0).
#' @return A strategy function(unit_price_cents, quantity).
bulk_pricing <- function(threshold, discount_cents) {
  check_whole_number(threshold, "threshold", minimum = 1)
  check_whole_number(discount_cents, "discount_cents")
  function(unit_price_cents, quantity) {
    check_price_inputs(unit_price_cents, quantity)
    unit <- as.numeric(unit_price_cents)
    if (quantity >= threshold) unit <- max(0, unit - discount_cents)
    unit * quantity
  }
}

#' Build a strategy from its name and a params list (as in strategy.json).
#'
#' @param name "regular", "percentage" or "bulk".
#' @param params Named list: `percent` for percentage; `threshold` and
#'   `discount_cents` for bulk.
#' @return A strategy function.
make_pricing_strategy <- function(name, params = list()) {
  switch(name,
    regular = regular_pricing(),
    percentage = percentage_pricing(params$percent),
    bulk = bulk_pricing(params$threshold, params$discount_cents),
    stop(errorCondition(sprintf("unknown pricing strategy '%s'", name), class = "unknown_strategy_error"))
  )
}

#' Context: price a line item with whatever strategy is passed in.
#'
#' @param strategy A strategy function.
#' @param unit_price_cents Unit price in cents.
#' @param quantity Units.
#' @return Total in cents (whole number stored as double).
#' @examples
#' price_line_item(percentage_pricing(10), 1999, 3) # 5397
price_line_item <- function(strategy, unit_price_cents, quantity) {
  if (!is.function(strategy)) stop("strategy must be a function")
  strategy(unit_price_cents, quantity)
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Strategy lesson: runs only when this file is executed.
#'
#' Prices the same line item with three pricing closures picked at run time
#' (regular, percentage, bulk) and shows the validation errors.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/strategy/strategy.R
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

  cat("== Strategy ==\n")
  strategies <- list(
    regular = make_pricing_strategy("regular"),
    "percentage 10%" = make_pricing_strategy("percentage", list(percent = 10)),
    "bulk (>= 10 items: 50 cents off each)" = make_pricing_strategy("bulk", list(threshold = 10, discount_cents = 50))
  )
  # price_line_item() only knows the signature f(unit_price_cents, quantity).
  for (name in names(strategies)) {
    show(sprintf("%s: 12 x 499 cents", name), price_line_item(strategies[[name]], 499, 12))
  }
  # Edge cases: percentage rounds half up; bulk does not apply below the threshold.
  show("percentage 10%: 1 x 5 cents (4.5 rounds to 5)", price_line_item(percentage_pricing(10), 5, 1))
  show("bulk: 9 x 499 cents (below threshold)", price_line_item(bulk_pricing(10, 50), 499, 9))
  show("regular: 0 items", price_line_item(regular_pricing(), 499, 0))
  # Error paths.
  show("make_pricing_strategy('bogo')", attempt(make_pricing_strategy("bogo")))
  show("percentage_pricing(150)", attempt(percentage_pricing(150)))
  show("regular: -1 items", attempt(price_line_item(regular_pricing(), 499, -1)))
})
