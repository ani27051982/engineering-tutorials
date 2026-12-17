# Unit tests: Template Method (data exporter).
#
# Author: Animesh Kumar Dubey

test_that("CSV writes the header, then the rows, in template order", {
  out <- CsvExporter$new(c("a", "b"))$export(list(c("1", "2"), c("3", "4")))
  expect_equal(out$lines, c("a,b", "1,2", "3,4"))
  expect_equal(out$steps, c("open", "header", "row:1", "row:2", "close"))
})

test_that("CSV without header skips the hook step", {
  out <- CsvExporter$new("a", include_header = FALSE)$export(list("1"))
  expect_equal(out$lines, "1")
  expect_equal(out$steps, c("open", "row:1", "close"))
})

test_that("csv_field quotes only when needed and doubles inner quotes", {
  expect_equal(csv_field("plain"), "plain")
  expect_equal(csv_field(""), "")
  expect_equal(csv_field(" keep spaces "), " keep spaces ")
  expect_equal(csv_field("a,b"), "\"a,b\"")
  expect_equal(csv_field("say \"hi\""), "\"say \"\"hi\"\"\"")
  expect_equal(csv_field("two\nlines"), "\"two\nlines\"")
  expect_equal(csv_field("cr\r"), "\"cr\r\"")
  expect_equal(csv_field(c("x", "y,z")), c("x", "\"y,z\"")) # vectorised
})

test_that("Markdown writes header, separator, rows and footer", {
  out <- MarkdownTableExporter$new(c("item", "price"))$export(list(c("Book", "1999"), c("Pen", "5")))
  expect_equal(out$lines, c("| item | price |", "| --- | --- |", "| Book | 1999 |", "| Pen | 5 |", "", "_2 rows_"))
  expect_equal(out$steps, c("open", "header", "row:1", "row:2", "footer", "close"))
})

test_that("Markdown footer is singular for one row and plural for zero", {
  md <- MarkdownTableExporter$new("x")
  expect_equal(md$footer_lines(1), c("", "_1 row_"))
  expect_equal(md$footer_lines(0), c("", "_0 rows_"))
  expect_equal(md$export(list())$steps, c("open", "header", "footer", "close"))
})

test_that("markdown_cell escapes the pipe and turns line breaks into <br>", {
  expect_equal(markdown_cell("a|b"), "a\\|b")
  expect_equal(markdown_cell("x\ny"), "x<br>y")
})

test_that("an exporter can be reused and each export starts fresh", {
  csv <- CsvExporter$new("a")
  expect_equal(csv$export(list("1"))$lines, c("a", "1"))
  expect_equal(csv$export(list("2"))$lines, c("a", "2"))
})

test_that("rows may come as lists of strings (as read from JSON)", {
  expect_equal(CsvExporter$new(list("a", "b"))$export(list(list("1", "2")))$lines, c("a,b", "1,2"))
})

test_that("errors: row width, no columns, unknown format", {
  expect_error(CsvExporter$new(c("a", "b"))$export(list(c("1", "2"), "3")), "row 2", class = "row_width_error")
  expect_error(CsvExporter$new(character(0)), class = "no_columns_error")
  expect_error(MarkdownTableExporter$new(list()), class = "no_columns_error")
  expect_error(create_exporter("xml", "a"), class = "unknown_format_error")
  expect_error(create_exporter("csv", character(0)), class = "export_error") # shared base class
})

test_that("the factory maps format names", {
  steps <- function(f) create_exporter(f, "a")$export(list("1"))$steps
  expect_equal(steps("csv"), c("open", "header", "row:1", "close"))
  expect_equal(steps("csv_no_header"), c("open", "row:1", "close"))
  expect_equal(steps("markdown"), c("open", "header", "row:1", "footer", "close"))
})

test_that("a new format only fills in the primitive step", {
  TsvExporter <- R6::R6Class("TsvExporter", inherit = DataExporter, public = list(
    format_row = function(row) paste(row, collapse = "\t")
  ))
  out <- TsvExporter$new(c("a", "b"))$export(list(c("1", "2")))
  expect_equal(out$lines, "1\t2")
  expect_equal(out$steps, c("open", "row:1", "close"))
})

test_that("the base class leaves format_row abstract", {
  expect_error(DataExporter$new("a")$export(list("1")), "abstract")
})
