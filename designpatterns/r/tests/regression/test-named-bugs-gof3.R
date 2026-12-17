# Named regressions for Template Method, Visitor and Interpreter: each test
# guards a bug that is easy to reintroduce. The test name says which bug.
#
# Author: Animesh Kumar Dubey

test_that("bug: a CSV quote inside a value must be doubled", {
  # Wrapping the value in quotes without doubling the inner ones ends the
  # field early.
  out <- CsvExporter$new("q", include_header = FALSE)$export(list("5\" disk"))
  expect_equal(out$lines, "\"5\"\" disk\"")
})

test_that("bug: a row width mismatch must fail before open", {
  # Validating inside the row loop wrote the header and the first rows, then
  # failed on the bad row.
  calls <- character(0)
  Spy <- R6::R6Class("Spy", inherit = DataExporter, public = list(
    header_lines = function(columns) { calls <<- c(calls, "header"); "h" },
    format_row = function(row) { calls <<- c(calls, "row"); paste(row, collapse = ",") }
  ))
  expect_error(Spy$new(c("a", "b"))$export(list(c("1", "2"), "3")), class = "row_width_error")
  expect_length(calls, 0)
})

test_that("bug: tax must be rounded per item, not on the total", {
  # Summing exact taxes and rounding once gave 1 cent for two 10-cent food
  # items instead of 1 + 1 = 2.
  tax <- TaxVisitor$new()
  ShoppingCart$new()$add(Food$new("Gum", 10, 5))$add(Food$new("Mint", 10, 5))$accept(tax)
  expect_equal(tax$total_cents(), 2)
})

test_that("bug: subtraction must be left associative", {
  # Right recursion (term ("-" expression)?) made 10 - 3 - 2 equal 9.
  expect_equal(parse_expression("10 - 3 - 2")$to_string(), "((10 - 3) - 2)")
  expect_identical(evaluate_source("10 - 3 - 2"), 5)
  expect_identical(evaluate_source("64 / 4 / 2"), 8)
})

test_that("bug: division must truncate toward zero, not floor like %/%", {
  # R's %/% floors: -7 %/% 2 is -4; the lesson's Divide must give -3.
  expect_identical(evaluate_source("-7 / 2"), -3)
  expect_identical(evaluate_source("7 / -2"), -3)
})
