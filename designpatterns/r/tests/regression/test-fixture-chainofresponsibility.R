# Regression: fixtures/regression/chainofresponsibility.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("chainofresponsibility")

test_that("chainofresponsibility fixture: chain order and limits match the file", {
  names <- character()
  limits <- list()
  h <- default_chain()
  while (!is.null(h)) {
    names <- c(names, h$name)
    limits[[h$name]] <- h$limit_cents
    h <- h$next_handler()
  }
  expect_equal(names, unlist(fx$order))
  expect_equal(limits, fx$limits)
})

for (case in fx$cases) {
  test_that(sprintf("chainofresponsibility fixture: %s", case$name), {
    actual <- tryCatch({
      r <- default_chain()$approve(case$inputs$amount_cents)
      list(approved_by = r$approved_by, path = as.list(r$path))
    }, invalid_amount_error = function(e) "error")
    expect_equal(actual, case$expected)
  })
}
