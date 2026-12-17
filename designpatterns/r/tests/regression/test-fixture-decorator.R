# Regression: fixtures/regression/decorator.json (menu is read from the file).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("decorator")

test_that("the built-in coffee menu matches the fixture menu", {
  menu <- coffee_menu()
  for (part in c("bases", "addons", "names")) {
    expect_equal(lapply(menu[[part]], identity)[sort(names(menu[[part]]))],
                 fx$menu[[part]][sort(names(fx$menu[[part]]))], ignore_attr = TRUE)
  }
})

for (case in fx$cases) {
  label <- paste(c(case$base, unlist(case$addons)), collapse = "+")
  test_that(sprintf("decorator fixture: %s", label), {
    drink <- order_coffee(case$base, unlist(case$addons), menu = fx$menu)
    expect_equal(drink$cost(), case$expected_cost)
    expect_equal(drink$description(), case$expected_description)
  })
}
