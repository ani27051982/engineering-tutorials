# Decorator pattern: wrap an object in another object with the same interface
# that adds behaviour (here: cost and description) before/after delegating.
# Each add-on is a separate wrapper, so any combination and order of add-ons
# works without a subclass per combination (EspressoWithMilkAndWhip...).
#
# Prices are integer cents, exactly as in fixtures/regression/decorator.json.
#
# Author: Animesh Kumar Dubey

#' The coffee menu: base prices, add-on prices (cents) and display names.
#'
#' @return A list with `bases`, `addons` and `names`.
coffee_menu <- function() {
  list(
    bases = list(espresso = 200L, house_blend = 150L),
    addons = list(milk = 50L, sugar = 20L, whip = 70L),
    names = list(
      espresso = "Espresso", house_blend = "House Blend",
      milk = "Milk", sugar = "Sugar", whip = "Whip"
    )
  )
}

#' Component interface: every beverage, plain or decorated, has cost() and
#' description().
Beverage <- R6::R6Class(
  "Beverage",
  public = list(
    #' @description Price in cents.
    #' @return Integer.
    cost = function() stop("cost() is abstract"),
    #' @description Display text such as "Espresso, Milk".
    #' @return String.
    description = function() stop("description() is abstract")
  )
)

#' Concrete component: a base drink with a fixed name and price.
BaseBeverage <- R6::R6Class(
  "BaseBeverage",
  inherit = Beverage,
  public = list(
    #' @description Create a base drink.
    #' @param name Display name.
    #' @param price_cents Price in cents.
    initialize = function(name, price_cents) {
      private$name <- name
      private$price <- price_cents
    },
    #' @description Price in cents.
    #' @return Integer.
    cost = function() private$price,
    #' @description Display name.
    #' @return String.
    description = function() private$name
  ),
  private = list(name = NULL, price = NULL)
)

#' Espresso (200 cents).
Espresso <- R6::R6Class(
  "Espresso",
  inherit = BaseBeverage,
  public = list(
    #' @description Create an espresso.
    initialize = function() super$initialize("Espresso", 200L)
  )
)

#' House Blend (150 cents).
HouseBlend <- R6::R6Class(
  "HouseBlend",
  inherit = BaseBeverage,
  public = list(
    #' @description Create a house blend.
    initialize = function() super$initialize("House Blend", 150L)
  )
)

#' Decorator base: holds the wrapped beverage and adds one add-on.
#'
#' Invariant: a decorator *is a* Beverage and *has a* Beverage, so wrappers
#' stack: Whip$new(Milk$new(Espresso$new())).
AddonDecorator <- R6::R6Class(
  "AddonDecorator",
  inherit = Beverage,
  public = list(
    #' @description Wrap a beverage with an add-on.
    #' @param inner Beverage being decorated.
    #' @param name Add-on display name.
    #' @param price_cents Add-on price in cents.
    initialize = function(inner, name, price_cents) {
      if (!inherits(inner, "Beverage")) stop("inner must be a Beverage")
      private$inner <- inner
      private$name <- name
      private$price <- price_cents
    },
    #' @description Inner cost plus this add-on.
    #' @return Integer cents.
    cost = function() private$inner$cost() + private$price,
    #' @description Inner description, then ", <add-on>".
    #' @return String.
    description = function() paste0(private$inner$description(), ", ", private$name)
  ),
  private = list(inner = NULL, name = NULL, price = NULL)
)

#' Milk add-on (+50 cents).
Milk <- R6::R6Class("Milk", inherit = AddonDecorator, public = list(
  #' @description Wrap a beverage with milk.
  #' @param inner Beverage.
  initialize = function(inner) super$initialize(inner, "Milk", 50L)
))

#' Sugar add-on (+20 cents).
Sugar <- R6::R6Class("Sugar", inherit = AddonDecorator, public = list(
  #' @description Wrap a beverage with sugar.
  #' @param inner Beverage.
  initialize = function(inner) super$initialize(inner, "Sugar", 20L)
))

#' Whip add-on (+70 cents).
Whip <- R6::R6Class("Whip", inherit = AddonDecorator, public = list(
  #' @description Wrap a beverage with whipped cream.
  #' @param inner Beverage.
  initialize = function(inner) super$initialize(inner, "Whip", 70L)
))

#' Build a decorated beverage from menu keys (data-driven decoration).
#'
#' @param base Base key, e.g. "espresso".
#' @param addons Character vector of add-on keys, applied in order.
#' @param menu Menu list as returned by coffee_menu().
#' @return A Beverage.
#' @examples
#' order_coffee("house_blend", c("milk", "sugar"))$cost() # 220
order_coffee <- function(base, addons = character(), menu = coffee_menu()) {
  if (is.null(menu$bases[[base]])) {
    stop(errorCondition(sprintf("unknown base '%s'", base), class = "unknown_menu_item_error"))
  }
  drink <- BaseBeverage$new(menu$names[[base]], menu$bases[[base]])
  for (key in addons) {
    if (is.null(menu$addons[[key]])) {
      stop(errorCondition(sprintf("unknown add-on '%s'", key), class = "unknown_menu_item_error"))
    }
    drink <- AddonDecorator$new(drink, menu$names[[key]], menu$addons[[key]])
  }
  drink
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Decorator lesson: runs only when this file is executed.
#'
#' Wraps beverages in add-on decorators by hand and through order_coffee(),
#' showing that cost and description build up layer by layer (prices in cents).
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript structural/decorator/decorator.R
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

  cat("== Decorator ==\n")
  # One line per drink: "<description> = <cost> cents".
  describe <- function(d) sprintf("%s = %d cents", d$description(), d$cost())
  drink <- Espresso$new()
  show("Espresso$new()", describe(drink))
  drink <- Milk$new(drink)
  show("Milk(Espresso)", describe(drink))
  drink <- Whip$new(Sugar$new(drink))
  show("Whip(Sugar(Milk(Espresso)))", describe(drink))
  # The same add-on twice is just two wrappers.
  double_milk <- Milk$new(Milk$new(HouseBlend$new()))
  show("Milk(Milk(HouseBlend))", describe(double_milk))
  # order_coffee() builds the chain from menu keys.
  latte <- order_coffee("house_blend", c("milk", "whip"))
  show("order_coffee('house_blend', c('milk', 'whip'))", describe(latte))
  show("order_coffee('espresso') with no add-ons", order_coffee("espresso")$cost())
  show("order_coffee('mocha')", attempt(order_coffee("mocha")))
  show("order_coffee('espresso', 'caramel')", attempt(order_coffee("espresso", "caramel")))
})
