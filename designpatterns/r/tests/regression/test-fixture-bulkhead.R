# Regression: fixtures/regression/bulkhead.json.
# Ops run against one fresh BulkheadRegistry; any failure is "error".
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("bulkhead")

#' Apply one fixture op; returns the fixture-encoded result.
bulkhead_op <- function(registry, op) {
  tryCatch({
    if (op[[1]] == "register") {
      registry$register(op[[2]], op[[3]], op[[4]])
      return(NULL)
    }
    b <- registry$get(op[[2]])
    switch(op[[1]],
      acquire = b$acquire(op[[3]]),
      release = b$release(op[[3]]),
      active = b$active_count(),
      queued = b$queued_count(),
      rejected = b$rejected_count(),
      saturated = b$is_saturated(),
      stop("unknown op ", op[[1]])
    )
  }, error = function(e) "error")
}

for (case in fx$cases) {
  test_that(sprintf("bulkhead fixture: %s", case$name), {
    registry <- BulkheadRegistry$new()
    for (i in seq_along(case$ops)) {
      expect_equal(bulkhead_op(registry, case$ops[[i]]), case$expected[[i]],
                   info = sprintf("op %d", i))
    }
  })
}
