# Visitor pattern: tax and shipping on a shopping cart. The elements are
# Book, Electronics and Food; each has accept(visitor), which calls the
# visitor method for its own kind (visitor$visit_book(self), ...). That is
# double dispatch: the item's class picks the method, the visitor's class
# picks the code.
#
# Operations are visitors (TaxVisitor, ShippingVisitor and WeightVisitor, the
# operation "added later" that needed no change to any item class). The cost
# is the other direction: a new item kind needs a new visit_* method on
# CartVisitor and on every visitor.
#
# R note: S3 generics (or a switch on class(item)) give the same per-class
# dispatch without accept(); the classic form is shown because it is the
# pattern every other language of the lesson uses.
#
# Money is whole cents and weight whole grams, kept in doubles (exact up to
# 2^53) to avoid 32-bit integer overflow. Results match
# fixtures/regression/visitor.json.
#
# Author: Animesh Kumar Dubey

#' Tax rate in percent per item kind.
TAX_PERCENT <- c(book = 0, electronics = 18, food = 5)

#' Signal an `invalid_item_error`.
#'
#' @param message Text.
#' @return Never returns.
invalid_item <- function(message) {
  stop(errorCondition(message, class = "invalid_item_error"))
}

#' Base element: validated, read-only name, price and weight, abstract accept().
CartItem <- R6::R6Class(
  "CartItem",
  public = list(
    #' @description Create a validated item.
    #' @param name Non-empty string.
    #' @param price_cents Whole number >= 0.
    #' @param weight_grams Whole number >= 0.
    initialize = function(name, price_cents, weight_grams) {
      if (!is.character(name) || length(name) != 1 || is.na(name) || !nzchar(name)) {
        invalid_item("name must be a non-empty string")
      }
      for (value in list(price_cents, weight_grams)) {
        if (!is.numeric(value) || length(value) != 1 || is.na(value) || value < 0 || value != floor(value)) {
          invalid_item("price and weight must be whole numbers >= 0")
        }
      }
      private$.name <- name
      private$.price <- as.numeric(price_cents)
      private$.weight <- as.numeric(weight_grams)
    },
    #' @description Call exactly one visit_* method of the visitor.
    #' @param visitor A CartVisitor.
    accept = function(visitor) stop("accept() is abstract")
  ),
  active = list(
    # Active bindings without a setter branch make the fields read-only, so an
    # item cannot change under a visitor halfway through a cart.
    #' @field name Display name.
    name = function(value) if (missing(value)) private$.name else stop("name is read-only"),
    #' @field price_cents Price in cents.
    price_cents = function(value) if (missing(value)) private$.price else stop("price_cents is read-only"),
    #' @field weight_grams Weight in grams.
    weight_grams = function(value) if (missing(value)) private$.weight else stop("weight_grams is read-only")
  ),
  private = list(.name = NULL, .price = NULL, .weight = NULL)
)

#' A book (tax 0 %).
Book <- R6::R6Class("Book", inherit = CartItem, public = list(
  #' @description Double dispatch: call visit_book.
  #' @param visitor A CartVisitor.
  accept = function(visitor) visitor$visit_book(self)
))

#' An electronics item (tax 18 %).
Electronics <- R6::R6Class("Electronics", inherit = CartItem, public = list(
  #' @description Double dispatch: call visit_electronics.
  #' @param visitor A CartVisitor.
  accept = function(visitor) visitor$visit_electronics(self)
))

#' A food item (tax 5 %).
Food <- R6::R6Class("Food", inherit = CartItem, public = list(
  #' @description Double dispatch: call visit_food.
  #' @param visitor A CartVisitor.
  accept = function(visitor) visitor$visit_food(self)
))

#' Build an item by kind name.
#'
#' @param kind "book", "electronics" or "food".
#' @param name Non-empty string.
#' @param price_cents Whole number >= 0.
#' @param weight_grams Whole number >= 0.
#' @return A CartItem.
create_item <- function(kind, name, price_cents, weight_grams) {
  cls <- switch(kind, book = Book, electronics = Electronics, food = Food,
                invalid_item(sprintf("unknown item kind '%s'", kind)))
  cls$new(name, price_cents, weight_grams)
}

#' Visitor interface: one method per item kind. Visitors keep their own
#' result, so the methods return nothing useful.
CartVisitor <- R6::R6Class(
  "CartVisitor",
  public = list(
    #' @description Called for every Book.
    #' @param book A Book.
    visit_book = function(book) stop("visit_book() is abstract"),
    #' @description Called for every Electronics item.
    #' @param item An Electronics.
    visit_electronics = function(item) stop("visit_electronics() is abstract"),
    #' @description Called for every Food item.
    #' @param item A Food.
    visit_food = function(item) stop("visit_food() is abstract")
  )
)

#' Object structure: holds items and walks a visitor over them.
ShoppingCart <- R6::R6Class(
  "ShoppingCart",
  public = list(
    #' @description Append an item.
    #' @param item A CartItem.
    #' @return The cart, invisibly, for chaining.
    add = function(item) {
      if (!inherits(item, "CartItem")) invalid_item("only CartItem objects can be added")
      private$.items[[length(private$.items) + 1]] <- item
      invisible(self)
    },
    #' @description The items in insertion order.
    #' @return List of CartItem.
    items = function() private$.items,
    #' @description Let the visitor see every item, in insertion order.
    #' @param visitor A CartVisitor.
    #' @return The visitor, invisibly.
    accept = function(visitor) {
      for (item in private$.items) item$accept(visitor)
      invisible(visitor)
    }
  ),
  private = list(.items = list())
)

#' `percent` of `amount`, rounded half up: adding 50 before the integer
#' division turns truncation into rounding (R's round() is banker's rounding).
#'
#' @param amount Whole number >= 0.
#' @param percent Whole number.
#' @return Whole number.
percent_half_up <- function(amount, percent) (amount * percent + 50) %/% 100

#' Ceiling of a / b for whole numbers.
#'
#' @param a Whole number >= 0.
#' @param b Whole number > 0.
#' @return Whole number.
ceil_div <- function(a, b) (a + b - 1) %/% b

#' Tax per item, rounded half up per item (two 10-cent food items pay
#' 1 + 1 cents, not round(0.5 + 0.5) = 1).
TaxVisitor <- R6::R6Class("TaxVisitor", inherit = CartVisitor,
  public = list(
    #' @description Tax a book.
    #' @param book A Book.
    visit_book = function(book) private$add(book$price_cents, "book"),
    #' @description Tax an electronics item.
    #' @param item An Electronics.
    visit_electronics = function(item) private$add(item$price_cents, "electronics"),
    #' @description Tax a food item.
    #' @param item A Food.
    visit_food = function(item) private$add(item$price_cents, "food"),
    #' @description Tax of each visited item, in visit order.
    #' @return Numeric vector.
    per_item_cents = function() private$amounts,
    #' @description Sum of the rounded item taxes.
    #' @return Whole number.
    total_cents = function() sum(private$amounts)
  ),
  private = list(
    amounts = numeric(0),
    add = function(price, kind) {
      private$amounts <- c(private$amounts, percent_half_up(price, TAX_PERCENT[[kind]]))
    }
  )
)

#' Shipping per item by weight: book 199 up to 500 g else 399; electronics
#' 499 + 100 per started kilogram; food 25 per started 100 g, at least 150.
ShippingVisitor <- R6::R6Class("ShippingVisitor", inherit = CartVisitor,
  public = list(
    #' @description Ship a book (500 g exactly is still the light rate).
    #' @param book A Book.
    visit_book = function(book) private$add(if (book$weight_grams <= 500) 199 else 399),
    #' @description Ship an electronics item.
    #' @param item An Electronics.
    visit_electronics = function(item) private$add(499 + 100 * ceil_div(item$weight_grams, 1000)),
    #' @description Ship a food item.
    #' @param item A Food.
    visit_food = function(item) private$add(max(150, 25 * ceil_div(item$weight_grams, 100))),
    #' @description Shipping of each visited item, in visit order.
    #' @return Numeric vector.
    per_item_cents = function() private$amounts,
    #' @description Sum of the item charges.
    #' @return Whole number.
    total_cents = function() sum(private$amounts)
  ),
  private = list(
    amounts = numeric(0),
    add = function(cents) private$amounts <- c(private$amounts, cents)
  )
)

#' The operation "added later": total weight. No item class changed for it.
WeightVisitor <- R6::R6Class("WeightVisitor", inherit = CartVisitor,
  public = list(
    #' @description Add a book's weight.
    #' @param book A Book.
    visit_book = function(book) private$grams <- private$grams + book$weight_grams,
    #' @description Add an electronics item's weight.
    #' @param item An Electronics.
    visit_electronics = function(item) private$grams <- private$grams + item$weight_grams,
    #' @description Add a food item's weight.
    #' @param item A Food.
    visit_food = function(item) private$grams <- private$grams + item$weight_grams,
    #' @description Total weight of the visited items.
    #' @return Whole number of grams.
    total_grams = function() private$grams
  ),
  private = list(grams = 0)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Visitor lesson: runs only when this file is executed.
#'
#' Runs tax, shipping and weight visitors over one shopping cart; each item's
#' accept() picks the visitor method for its kind (double dispatch).
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/visitor/visitor.R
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

  cat("== Visitor ==\n")
  cart <- ShoppingCart$new()
  cart$add(create_item("book", "R Programming", 3999, 450))
  cart$add(create_item("electronics", "Headphones", 12999, 1200))
  cart$add(create_item("food", "Coffee beans", 1599, 1000))
  show("items", vapply(cart$items(), function(i) i$name, character(1)))
  tax <- cart$accept(TaxVisitor$new())
  show("TaxVisitor per item (0% / 18% / 5%, cents)", tax$per_item_cents())
  show("TaxVisitor total", tax$total_cents())
  shipping <- cart$accept(ShippingVisitor$new())
  show("ShippingVisitor per item (cents)", shipping$per_item_cents())
  show("ShippingVisitor total", shipping$total_cents())
  # WeightVisitor is the operation added later: no item class changed for it.
  show("WeightVisitor total grams", cart$accept(WeightVisitor$new())$total_grams())
  # Edge case: an empty cart.
  show("TaxVisitor on an empty cart", ShoppingCart$new()$accept(TaxVisitor$new())$total_cents())
  book <- cart$items()[[1]]
  show("book$price_cents <- 1 (read-only field)", attempt(book$price_cents <- 1))
  show("create_item('toy', ...)", attempt(create_item("toy", "Kite", 999, 300)))
  show("create_item('book', 'Bad', -1, 10)", attempt(create_item("book", "Bad", -1, 10)))
})
