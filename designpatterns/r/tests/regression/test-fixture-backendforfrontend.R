# Regression: fixtures/regression/backendforfrontend.json.
# One catalog behind a mobile and a web BFF, configured from the file.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("backendforfrontend")
catalog <- CatalogService$new(fx$products)
mobile <- MobileBff$new(catalog, fx$mobile_page_size)
web <- WebBff$new(catalog, fx$web_page_size, fx$related_limit)

for (case in fx$cases) {
  test_that(sprintf("backend for frontend fixture: %s", case$name), {
    for (r in case$requests) {
      bff <- if (r$client == "mobile") mobile else web
      got <- tryCatch(
        switch(r$op, product_list = bff$product_list(r$arg), product_detail = bff$product_detail(r$arg)),
        error = function(e) "error"
      )
      expect_equal(got, r$expected, info = sprintf("%s %s(%s)", r$client, r$op, r$arg))
    }
  })
}
