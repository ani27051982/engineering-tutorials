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

#' Validate unit price and quantity shared by all strategies.
#'
#' @param unit_price_cents Non-negative whole number.
#' @param quantity Non-negative whole number.
#' @return NULL, invisibly.
check_price_inputs <- function(unit_price_cents, quantity) {
  check_whole_number(unit_price_cents, "unit_price_cents")
  check_whole_number(quantity, "quantity")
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
