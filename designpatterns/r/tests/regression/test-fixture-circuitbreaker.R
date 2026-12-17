# Regression: fixtures/regression/circuitbreaker.json.
# result: "ok" (call succeeded), "error" (call ran and failed),
# "rejected" (breaker refused without calling).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("circuitbreaker")

for (case in fx$cases) {
  test_that(sprintf("circuit breaker fixture: %s", case$name), {
    now <- 0
    cb <- CircuitBreaker$new(case$failure_threshold, case$reset_timeout_ms, clock = function() now)
    for (i in seq_along(case$steps)) {
      step <- case$steps[[i]]
      now <- step$t
      fn <- if (step$outcome == "success") function() "ok" else function() stop("backend failure")
      result <- tryCatch({
        cb$call(fn)
        "ok"
      }, circuit_open_error = function(e) "rejected", error = function(e) "error")
      expect_equal(list(result = result, state = cb$state()), case$expected[[i]], info = sprintf("step %d", i))
    }
  })
}
