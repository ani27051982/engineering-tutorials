# Regression: fixtures/regression/abstractfactory.json. Every op is
# independent; "error" means factory_for() or a widget creation failed.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("abstractfactory")

test_that("abstractfactory fixture: known themes", {
  expect_equal(themes(), unlist(fx$themes))
})

widget_op <- function(op) {
  tryCatch({
    f <- factory_for(op[[2]])
    switch(op[[1]],
      factory = f$theme(),
      button = f$create_button(op[[3]])$render(),
      checkbox = f$create_checkbox(op[[3]], op[[4]])$render(),
      dialog = as.list(LoginDialog$new(f)$render()),
      stop("unknown op ", op[[1]])
    )
  }, unknown_theme_error = function(e) "error", blank_label_error = function(e) "error")
}

for (case in fx$cases) {
  test_that(sprintf("abstractfactory fixture: %s", case$name), {
    for (i in seq_along(case$ops)) {
      expect_equal(widget_op(case$ops[[i]]), case$expected[[i]], info = sprintf("op %d", i))
    }
  })
}
