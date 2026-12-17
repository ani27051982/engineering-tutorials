# Regression: fixtures/regression/state.json ("error" = event rejected).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("state")

for (case in fx$cases) {
  test_that(sprintf("state fixture: %s", case$name), {
    order <- Order$new()
    expect_equal(order$state(), fx$initial_state)
    for (i in seq_along(case$events)) {
      before <- order$state()
      got <- tryCatch(order$handle(case$events[[i]]), invalid_transition_error = function(e) "error")
      expect_equal(got, case$expected[[i]])
      if (got == "error") expect_equal(order$state(), before) # unchanged on error
    }
  })
}
