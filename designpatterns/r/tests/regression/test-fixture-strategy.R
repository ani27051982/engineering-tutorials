# Regression: fixtures/regression/strategy.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("strategy")

for (i in seq_along(fx$cases)) {
  case <- fx$cases[[i]]
  test_that(sprintf("strategy fixture %d: %s %d x %d", i, case$strategy, case$unit_price_cents, case$quantity), {
    strategy <- make_pricing_strategy(case$strategy, case$params)
    expect_equal(price_line_item(strategy, case$unit_price_cents, case$quantity), case$expected_cents)
  })
}
