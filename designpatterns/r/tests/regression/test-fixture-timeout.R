# Regression: fixtures/regression/timeout.json.
# The calls run in order on one Deadline started at time 0, each through a
# SimulatedDownstream; result is "ok", "timeout" or "skipped".
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("timeout")

for (case in fx$cases) {
  test_that(sprintf("timeout fixture: %s", case$name), {
    clock <- ManualClock$new(0)
    deadline <- Deadline$new(clock$now, case$budget_ms)
    for (i in seq_along(case$calls)) {
      call <- case$calls[[i]]
      downstream <- SimulatedDownstream$new(clock, call$duration_ms, call$service)
      given <- 0
      # Record the timeout the downstream was actually handed.
      recording <- function(timeout_ms) {
        given <<- timeout_ms
        downstream$call(timeout_ms)
      }
      result <- tryCatch({
        deadline$call(recording, call$timeout_ms)
        "ok"
      },
      call_timeout_error = function(e) "timeout",
      deadline_exceeded_error = function(e) "skipped")
      got <- list(result = result, timeout_ms = given, remaining_ms = deadline$remaining_ms())
      expect_equal(got, case$expected[[i]], info = sprintf("call %d (%s)", i, call$service))
    }
  })
}
