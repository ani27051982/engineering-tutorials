# Regression: fixtures/regression/observer.json.
# Each subscriber's handler records "subscriber:message", so the log is the
# real delivery order produced by EventBus$publish().
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("observer")

for (case in fx$cases) {
  test_that(sprintf("observer fixture: %s", case$name), {
    bus <- EventBus$new()
    log <- character()
    # Build each handler in its own function call so it captures ITS name.
    # Two R pitfalls are avoided here:
    #   * a closure created directly in the loop would see the loop
    #     variable's LAST value (closures capture variables, not values);
    #   * without force(), `name` stays a lazy promise for `op[[2]]` and is
    #     evaluated only at publish time, when `op` is the publish op.
    recorder <- function(name) {
      force(name)
      function(message, topic) log <<- c(log, paste0(name, ":", message))
    }
    for (op in case$ops) {
      switch(op[[1]],
        subscribe = bus$subscribe(op[[2]], op[[3]], recorder(op[[2]])),
        unsubscribe = bus$unsubscribe(op[[2]], op[[3]]),
        publish = bus$publish(op[[2]], op[[3]]),
        stop("unknown op ", op[[1]])
      )
    }
    expect_equal(log, as.character(unlist(case$expected)))
  })
}
