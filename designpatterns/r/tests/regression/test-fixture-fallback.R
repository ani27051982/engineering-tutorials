# Regression: fixtures/regression/fallback.json.
# Each request scripts what the primary does: return `value` or fail.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("fallback")

for (case in fx$cases) {
  test_that(sprintf("fallback fixture: %s", case$name), {
    next_request <- NULL
    primary <- function(key) {
      if (next_request$primary == "ok") next_request$value else stop("recommendation engine down")
    }
    default_value <- case$default
    supplier <- if (is.null(default_value)) NULL else function() default_value
    chain <- FallbackChain$new(primary, supplier)
    for (i in seq_along(case$requests)) {
      next_request <- case$requests[[i]]
      got <- tryCatch(chain$get(next_request$key), no_fallback_left_error = function(e) "error")
      expect_equal(got, case$expected[[i]], info = sprintf("request %d", i))
    }
  })
}
