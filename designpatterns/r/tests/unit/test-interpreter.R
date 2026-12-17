# Unit tests: Interpreter (integer arithmetic expressions).
#
# Author: Animesh Kumar Dubey

kinds <- function(tokens) vapply(tokens, function(t) t$kind, "")
texts <- function(tokens) vapply(tokens, function(t) t$text, "")

test_that("tokenize finds kinds and skips whitespace", {
  toks <- tokenize(" a1_+\t(42)\r\n")
  expect_equal(kinds(toks), c("identifier", "operator", "operator", "number", "operator"))
  expect_equal(texts(toks), c("a1_", "+", "(", "42", ")"))
  expect_length(tokenize(""), 0)
})

test_that("tokenize rejects bad characters and huge literals", {
  for (bad in c("2 $ 3", "1.5", "\u00e9", "9007199254740992", "9007199254740993", "123456789012345678")) {
    expect_error(tokenize(bad), class = "expression_syntax_error")
  }
  expect_equal(texts(tokenize("9007199254740991")), "9007199254740991")
})

test_that("parse builds the expected tree", {
  tree <- parse_expression("(a + 1) * -b")
  expect_s3_class(tree, "Multiply")
  expect_s3_class(tree$left, "Add")
  expect_s3_class(tree$right, "Negate")
  expect_equal(tree$right$operand$name, "b")
})

test_that("precedence, associativity and canonical form", {
  cases <- list(
    list("1 + 2 * 3", "(1 + (2 * 3))", 7), list("(1 + 2) * 3", "((1 + 2) * 3)", 9),
    list("10 - 3 - 2", "((10 - 3) - 2)", 5), list("100 / 10 / 5", "((100 / 10) / 5)", 2),
    list("-2 * -3", "((-2) * (-3))", 6), list("--4", "(-(-4))", 4), list("((7))", "7", 7)
  )
  for (c in cases) {
    tree <- parse_expression(c[[1]])
    expect_equal(tree$to_string(), c[[2]], info = c[[1]])
    expect_identical(tree$evaluate(), c[[3]], info = c[[1]])
  }
})

test_that("the canonical string parses back to the same canonical string", {
  text <- parse_expression("a * (b - -c) / 4 + 1")$to_string()
  expect_equal(parse_expression(text)$to_string(), text)
})

test_that("division truncates toward zero, unlike %/%", {
  expect_identical(evaluate_source("-7 / 2"), -3)
  expect_identical(evaluate_source("7 / -2"), -3)
  expect_identical(evaluate_source("-7 / -2"), 3)
})

test_that("one tree serves many contexts (named list or named vector)", {
  tree <- parse_expression("x * x")
  expect_identical(tree$evaluate(list(x = 3)), 9)
  expect_identical(tree$evaluate(c(x = -4)), 16)
})

test_that("unknown variables are case sensitive", {
  expect_error(evaluate_source("Price", list(price = 1)), class = "unknown_variable_error")
})

test_that("division by zero, even when the left side is zero", {
  for (src in c("1 / 0", "0 * (1 / 0)", "1 / (2 - 2)")) {
    expect_error(evaluate_source(src), class = "division_by_zero_error")
  }
})

test_that("syntax errors", {
  for (src in c("", "   ", "1 +", "(1 + 2", "1 + 2)", "1 2", "* 3", "()", "3 (4)", "-")) {
    expect_error(parse_expression(src), class = "expression_syntax_error")
  }
})

test_that("every error shares the expression_error class", {
  expect_error(parse_expression("1 +"), class = "expression_error")
  expect_error(evaluate_source("x"), class = "expression_error")
  expect_error(evaluate_source("1 / 0"), class = "expression_error")
})

test_that("a result that would lose precision is an error, not a rounded number", {
  expect_error(evaluate_source("x * x", list(x = 9007199254740991)), class = "expression_overflow_error")
  expect_identical(evaluate_source("9007199254740991"), 9007199254740991)
})

test_that("nodes can be built by hand", {
  tree <- Divide$new(Number$new(-9), Number$new(4))
  expect_equal(tree$to_string(), "(-9 / 4)")
  expect_identical(tree$evaluate(), -2)
})
