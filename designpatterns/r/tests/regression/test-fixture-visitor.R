# Regression: fixtures/regression/visitor.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("visitor")

test_that("visitor fixture: tax rates match", {
  expect_equal(as.list(TAX_PERCENT), lapply(fx$tax_percent, as.numeric)[names(TAX_PERCENT)])
  expect_setequal(names(fx$tax_percent), names(TAX_PERCENT))
})

for (case in fx$cases) {
  test_that(sprintf("visitor fixture: %s", case$name), {
    build <- function() {
      cart <- ShoppingCart$new()
      for (it in case$items) cart$add(create_item(it$kind, it$name, it$price_cents, it$weight_grams))
      cart
    }
    if (identical(case$expected, "error")) {
      expect_error(build(), class = "invalid_item_error")
      return(invisible())
    }
    cart <- build()
    tax <- TaxVisitor$new(); ship <- ShippingVisitor$new(); weight <- WeightVisitor$new()
    cart$accept(tax); cart$accept(ship); cart$accept(weight)
    e <- case$expected
    nums <- function(x) as.numeric(unlist(x))
    expect_identical(tax$per_item_cents(), nums(e$tax_cents))
    expect_identical(tax$total_cents(), as.numeric(e$tax_total_cents))
    expect_identical(ship$per_item_cents(), nums(e$shipping_cents))
    expect_identical(ship$total_cents(), as.numeric(e$shipping_total_cents))
    expect_identical(weight$total_grams(), as.numeric(e$weight_total_grams))
  })
}
