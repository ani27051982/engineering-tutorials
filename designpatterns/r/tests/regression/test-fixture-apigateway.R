# Regression: fixtures/regression/apigateway.json.
# Checked twice: the pure match_route() and the ApiGateway built from the
# same table (with the route table added in file order).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("apigateway")

for (case in fx$cases) {
  test_that(sprintf("api gateway fixture: %s", case$name), {
    gw <- ApiGateway$new()
    for (r in case$routes) gw$add_route(r[[1]], r[[2]])
    for (req in case$requests) {
      expect_equal(match_route(case$routes, req$path), req$expected, info = req$path)
      expect_equal(gw$route(req$path), req$expected, info = req$path)
    }
  })
}
