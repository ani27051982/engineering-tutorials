# Regression: dsa/fixtures/regression/algorithms/searching.json (binary_search, lower_bound).
#
# Author: Animesh Kumar Dubey

fixture <- read_fixture("algorithms/searching.json")

for (case in fixture$cases) {
  test_that(paste("searching fixture:", case$name), {
    expect_equal(binary_search(case$array, case$target), case$binary_search)
    expect_equal(lower_bound(case$array, case$target), case$lower_bound)
  })
}
