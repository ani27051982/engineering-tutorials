# Integration: Visitor totals exported through the Template Method exporters.
#
# The cart is priced by two visitors (tax and shipping, one amount per item);
# the per-item amounts become table rows, and the same rows go out once as
# CSV and once as a Markdown table. Neither pattern knows about the other:
# the visitors produce numbers, the exporters consume strings.
#
# Author: Animesh Kumar Dubey

report_columns <- c("item", "price_cents", "tax_cents", "shipping_cents")

#' One row per item plus a TOTAL row, all cells as text.
cart_report_rows <- function(cart) {
  tax <- TaxVisitor$new()
  shipping <- ShippingVisitor$new()
  cart$accept(tax)
  cart$accept(shipping)
  items <- cart$items()
  # sprintf("%.0f") keeps large whole numbers out of scientific notation.
  cents <- function(x) sprintf("%.0f", x)
  rows <- Map(function(item, t, s) c(item$name, cents(item$price_cents), cents(t), cents(s)),
              items, tax$per_item_cents(), shipping$per_item_cents())
  total_price <- sum(vapply(items, function(i) i$price_cents, numeric(1)))
  c(unname(rows), list(c("TOTAL", cents(total_price), cents(tax$total_cents()), cents(shipping$total_cents()))))
}

sample_cart <- function() {
  ShoppingCart$new()$
    add(Book$new("Dune", 1999, 400))$
    add(Electronics$new("Headphones", 4999, 250))$
    add(Food$new("Coffee beans", 1250, 1000))
}

test_that("the cart report as CSV", {
  out <- create_exporter("csv", report_columns)$export(cart_report_rows(sample_cart()))
  expect_equal(out$lines, c(
    "item,price_cents,tax_cents,shipping_cents",
    "Dune,1999,0,199",
    "Headphones,4999,900,599",
    "Coffee beans,1250,63,250",
    "TOTAL,8248,963,1048"
  ))
})

test_that("the cart report as a Markdown table", {
  out <- create_exporter("markdown", report_columns)$export(cart_report_rows(sample_cart()))
  expect_equal(out$lines, c(
    "| item | price_cents | tax_cents | shipping_cents |",
    "| --- | --- | --- | --- |",
    "| Dune | 1999 | 0 | 199 |",
    "| Headphones | 4999 | 900 | 599 |",
    "| Coffee beans | 1250 | 63 | 250 |",
    "| TOTAL | 8248 | 963 | 1048 |",
    "",
    "_4 rows_"
  ))
  expect_equal(tail(out$steps, 2), c("footer", "close"))
})

test_that("item names with commas survive the CSV export", {
  cart <- ShoppingCart$new()$add(Food$new("Nuts, salted", 400, 200))
  out <- CsvExporter$new(report_columns, include_header = FALSE)$export(cart_report_rows(cart))
  expect_equal(out$lines, c("\"Nuts, salted\",400,20,150", "TOTAL,400,20,150"))
})

test_that("an empty cart exports only the TOTAL row", {
  out <- create_exporter("csv_no_header", report_columns)$export(cart_report_rows(ShoppingCart$new()))
  expect_equal(out$lines, "TOTAL,0,0,0")
})
