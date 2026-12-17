# Regression: fixtures/regression/saga.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("saga")

for (case in fx$cases) {
  test_that(sprintf("saga fixture: %s", case$name), {
    steps <- lapply(case$steps, function(s) {
      saga_step(s$name, action = function(ctx) if (isTRUE(s$fail)) stop(s$name, " failed"))
    })
    res <- SagaOrchestrator$new(steps)$execute()
    expect_equal(res$status, case$expected$status)
    expect_equal(res$log, unlist(case$expected$log))
  })
}
