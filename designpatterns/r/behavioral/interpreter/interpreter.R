# Interpreter pattern: a tiny integer arithmetic language. Each grammar rule
# is an R6 class with evaluate(context) and to_string(); a sentence such as
# "(price + 1) * qty" becomes a tree of those objects
#
#   Multiply(Add(Variable("price"), Number(1)), Variable("qty"))
#
# and evaluate(list(price = 9, qty = 2)) walks it. Parse once, evaluate many
# times.
#
# tokenize() turns text into tokens; parse_expression() (not `parse`, which
# is base R) is a recursive-descent parser with one function per rule:
#
#   expression := term (("+" | "-") term)*      left associative
#   term       := unary (("*" | "/") unary)*    left associative
#   unary      := "-" unary | primary           binds tightest
#   primary    := NUMBER | IDENTIFIER | "(" expression ")"
#
# Values are doubles holding whole numbers, exact up to 2^53 - 1. A result
# outside that range would silently lose digits, so it is an error
# (`expression_overflow_error`). Divide truncates toward zero (-7 / 2 = -3),
# not R's %/%, which floors (-7 %/% 2 = -4). Every condition here carries the
# class `expression_error`. Results match fixtures/regression/interpreter.json.
#
# Author: Animesh Kumar Dubey

#' The largest number literal and the largest exact result, 2^53 - 1.
MAX_LITERAL <- 2^53 - 1

#' Most tokens one expression may have; every operator adds a level to the tree.
MAX_TOKENS <- 1000

#' Deepest nesting of parentheses and unary minus, counted together.
MAX_NESTING <- 100

#' Signal an expression error with a specific class.
#'
#' @param message Text.
#' @param class Specific condition class.
#' @return Never returns.
expression_error <- function(message, class) {
  stop(errorCondition(message, class = c(class, "expression_error")))
}

#' Signal an `expression_syntax_error`.
#'
#' @param message Text.
#' @return Never returns.
syntax_error <- function(message) expression_error(message, "expression_syntax_error")

#' A token: list(kind = "number" | "identifier" | "operator", text = ...).
#'
#' @param kind Token kind.
#' @param text Source text of the token.
#' @return A list of class "token".
new_token <- function(kind, text) structure(list(kind = kind, text = text), class = "token")

#' Split source text into tokens; spaces, tabs, CR and LF are skipped.
#'
#' @param source One string.
#' @return List of tokens.
#' @examples
#' vapply(tokenize("a + 12"), function(t) t$kind, "") # identifier operator number
tokenize <- function(source) {
  chars <- strsplit(source, "")[[1]]
  tokens <- list()
  i <- 1
  n <- length(chars)
  # Character classes by explicit ASCII sets: [[:alpha:]] and \d may match
  # letters and digits of other scripts in some locales.
  digits <- as.character(0:9)
  ident_start <- c(letters, LETTERS, "_")
  while (i <= n) {
    ch <- chars[[i]]
    start <- i
    if (ch %in% c(" ", "\t", "\r", "\n")) {
      i <- i + 1
    } else if (ch %in% digits) {
      while (i <= n && chars[[i]] %in% digits) i <- i + 1
      text <- paste(chars[start:(i - 1)], collapse = "")
      # Compare as text: a double cannot tell 2^53 from 2^53 + 1.
      significant <- sub("^0+(?=.)", "", text, perl = TRUE)
      if (nchar(significant) > 16 || (nchar(significant) == 16 && significant > "9007199254740991")) {
        syntax_error(sprintf("number literal %s is too large", text))
      }
      tokens[[length(tokens) + 1]] <- new_token("number", text)
    } else if (ch %in% ident_start) {
      while (i <= n && chars[[i]] %in% c(ident_start, digits)) i <- i + 1
      tokens[[length(tokens) + 1]] <- new_token("identifier", paste(chars[start:(i - 1)], collapse = ""))
    } else if (ch %in% c("+", "-", "*", "/", "(", ")")) {
      tokens[[length(tokens) + 1]] <- new_token("operator", ch)
      i <- i + 1
    } else {
      syntax_error(sprintf("unexpected character '%s' at %d", ch, i - 1))
    }
  }
  tokens
}

#' Stop with `expression_overflow_error` unless x is exact (|x| <= 2^53 - 1).
#'
#' @param x Numeric value.
#' @return x.
checked <- function(x) {
  if (abs(x) > MAX_LITERAL) expression_error("result outside +-(2^53 - 1)", "expression_overflow_error")
  x
}

#' Base class of the expression tree.
Expression <- R6::R6Class(
  "Expression",
  public = list(
    #' @description Evaluate against a context.
    #' @param context Named list (or named numeric vector) of variable values.
    #' @return Whole number (double).
    evaluate = function(context = list()) stop("evaluate() is abstract"),
    #' @description Canonical, fully parenthesised text.
    #' @return One string.
    to_string = function() stop("to_string() is abstract"),
    #' @description Print the canonical text.
    #' @param ... Ignored.
    print = function(...) {
      cat("<Expression>", self$to_string(), "\n")
      invisible(self)
    }
  )
)

#' An integer literal.
Number <- R6::R6Class("Number", inherit = Expression, public = list(
  #' @field value The number.
  value = NULL,
  #' @description Create a literal.
  #' @param value Whole number.
  initialize = function(value) self$value <- as.numeric(value),
  #' @description The value itself.
  #' @param context Ignored.
  #' @return The value.
  evaluate = function(context = list()) self$value,
  #' @description Its digits ("-" for a negative value built by hand).
  #' @return One string.
  to_string = function() sprintf("%.0f", self$value)
))

#' A variable looked up in the context (case sensitive).
Variable <- R6::R6Class("Variable", inherit = Expression, public = list(
  #' @field name Variable name.
  name = NULL,
  #' @description Create a variable reference.
  #' @param name Identifier.
  initialize = function(name) self$name <- name,
  #' @description Look the name up.
  #' @param context Named list or vector.
  #' @return The value; `unknown_variable_error` if missing.
  evaluate = function(context = list()) {
    if (!self$name %in% names(context)) {
      expression_error(sprintf("unknown variable '%s'", self$name), "unknown_variable_error")
    }
    as.numeric(context[[self$name]])
  },
  #' @description The name.
  #' @return One string.
  to_string = function() self$name
))

#' Unary minus.
Negate <- R6::R6Class("Negate", inherit = Expression, public = list(
  #' @field operand The negated expression.
  operand = NULL,
  #' @description Create a negation.
  #' @param operand An Expression.
  initialize = function(operand) self$operand <- operand,
  #' @description Minus the operand.
  #' @param context Named list or vector.
  #' @return Whole number.
  evaluate = function(context = list()) {
    # 0 - x instead of -x: -0 would otherwise print as "-0".
    0 - self$operand$evaluate(context)
  },
  #' @description "(-x)".
  #' @return One string.
  to_string = function() paste0("(-", self$operand$to_string(), ")")
))

#' Base of the four binary operators: both operands are always evaluated,
#' left first, so 0 * (1 / 0) is an error rather than a silent 0.
BinaryExpression <- R6::R6Class("BinaryExpression", inherit = Expression,
  public = list(
    #' @field left Left operand.
    left = NULL,
    #' @field right Right operand.
    right = NULL,
    #' @description Create the node.
    #' @param left An Expression.
    #' @param right An Expression.
    initialize = function(left, right) {
      self$left <- left
      self$right <- right
    },
    #' @description Evaluate both sides, then combine them.
    #' @param context Named list or vector.
    #' @return Whole number.
    evaluate = function(context = list()) {
      a <- self$left$evaluate(context)
      b <- self$right$evaluate(context)
      checked(private$combine(a, b))
    },
    #' @description "(left op right)".
    #' @return One string.
    to_string = function() {
      paste0("(", self$left$to_string(), " ", private$symbol, " ", self$right$to_string(), ")")
    }
  ),
  private = list(symbol = "?", combine = function(a, b) stop("combine() is abstract"))
)

#' left + right.
Add <- R6::R6Class("Add", inherit = BinaryExpression,
  private = list(symbol = "+", combine = function(a, b) a + b))

#' left - right.
Subtract <- R6::R6Class("Subtract", inherit = BinaryExpression,
  private = list(symbol = "-", combine = function(a, b) a - b))

#' left * right.
Multiply <- R6::R6Class("Multiply", inherit = BinaryExpression,
  private = list(symbol = "*", combine = function(a, b) a * b))

#' left / right, truncated toward zero.
Divide <- R6::R6Class("Divide", inherit = BinaryExpression,
  private = list(symbol = "/", combine = function(a, b) {
    if (b == 0) expression_error("division by zero", "division_by_zero_error")
    # Divide the magnitudes and put the sign back: truncation toward zero.
    q <- abs(a) %/% abs(b)
    if ((a < 0) != (b < 0)) 0 - q else q
  }))

#' Parse the whole of `source` into an expression tree.
#'
#' @param source One string.
#' @return An Expression; `expression_syntax_error` for malformed input.
#' @examples
#' rule <- parse_expression("price * qty - qty / 10 * price") # every tenth item free
#' rule$evaluate(list(price = 1000, qty = 25)) # 23000
#' rule$to_string() # "((price * qty) - ((qty / 10) * price))"
parse_expression <- function(source) {
  tokens <- tokenize(source)
  # Parser and tree are recursive: without limits a long or deeply nested input
  # overflows the stack instead of being a syntax error.
  if (length(tokens) > MAX_TOKENS) syntax_error(sprintf("more than %d tokens", MAX_TOKENS))
  pos <- 1
  nesting <- 0

  is_op <- function(symbols) {
    pos <= length(tokens) && tokens[[pos]]$kind == "operator" && tokens[[pos]]$text %in% symbols
  }
  take <- function() {
    if (pos > length(tokens)) syntax_error("unexpected end of input")
    tok <- tokens[[pos]]
    pos <<- pos + 1
    tok
  }

  enter <- function() {
    nesting <<- nesting + 1
    if (nesting > MAX_NESTING) syntax_error(sprintf("nested deeper than %d levels", MAX_NESTING))
  }
  # A loop, not right recursion: `term ("-" expression)?` would parse
  # 10 - 3 - 2 as 10 - (3 - 2).
  expression <- function() {
    node <- term()
    while (is_op(c("+", "-"))) {
      cls <- if (take()$text == "+") Add else Subtract
      node <- cls$new(node, term())
    }
    node
  }
  term <- function() {
    node <- unary()
    while (is_op(c("*", "/"))) {
      cls <- if (take()$text == "*") Multiply else Divide
      node <- cls$new(node, unary())
    }
    node
  }
  unary <- function() {
    if (is_op("-")) {
      take()
      enter()
      operand <- unary()
      nesting <<- nesting - 1
      return(Negate$new(operand))
    }
    primary()
  }
  primary <- function() {
    tok <- take()
    if (tok$kind == "number") return(Number$new(as.numeric(tok$text)))
    if (tok$kind == "identifier") return(Variable$new(tok$text))
    if (tok$text == "(") {
      enter()
      node <- expression()
      if (!is_op(")")) syntax_error("expected ')'")
      take()
      nesting <<- nesting - 1
      return(node)
    }
    syntax_error(sprintf("unexpected '%s'", tok$text))
  }

  tree <- expression()
  if (pos <= length(tokens)) syntax_error(sprintf("unexpected '%s' after the expression", tokens[[pos]]$text))
  tree
}

#' Parse and evaluate in one call. Keep the tree from parse_expression() when
#' the same rule is evaluated often.
#'
#' @param source One string.
#' @param context Named list or vector of variable values.
#' @return Whole number (double).
evaluate_source <- function(source, context = list()) parse_expression(source)$evaluate(context)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Interpreter lesson: runs only when this file is executed.
#'
#' Parses arithmetic rules into an expression tree once and evaluates the tree
#' with different variables, plus the syntax, variable and arithmetic errors.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/interpreter/interpreter.R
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

  cat("== Interpreter ==\n")
  show("tokenize('price*2') kinds", vapply(tokenize("price*2"), function(t) t$kind, character(1)))
  rule <- parse_expression("(price + 1) * qty - discount")
  show("parse_expression('(price + 1) * qty - discount')$to_string()", rule$to_string())
  # Parse once, evaluate many times with different contexts.
  show("evaluate(price = 9, qty = 2, discount = 5)", rule$evaluate(list(price = 9, qty = 2, discount = 5)))
  show("evaluate(price = 99, qty = 3, discount = 0)", rule$evaluate(list(price = 99, qty = 3, discount = 0)))
  # Left associativity and precedence come from the grammar, one rule per function.
  show("evaluate_source('10 - 3 - 2')", evaluate_source("10 - 3 - 2"))
  show("evaluate_source('2 + 3 * 4')", evaluate_source("2 + 3 * 4"))
  # Edge case: division truncates toward zero, unlike R's %/%.
  show("evaluate_source('-7 / 2') (R's -7 %/% 2 is -4)", evaluate_source("-7 / 2"))
  show("evaluate_source('x + 1') with no x", attempt(evaluate_source("x + 1")))
  show("evaluate_source('1 / (2 - 2)')", attempt(evaluate_source("1 / (2 - 2)")))
  show("parse_expression('(1 + 2')", attempt(parse_expression("(1 + 2")))
  show("parse_expression('2 $ 3')", attempt(parse_expression("2 $ 3")))
  show("evaluate_source('9007199254740991 + 1')", attempt(evaluate_source("9007199254740991 + 1")))
})
