# Regression: fixtures/regression/pubsub.json.
# One broker per case on a fake clock that starts at 0.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("pubsub")

run_pubsub_op <- function(broker, clock, op) {
  tryCatch(switch(op[[1]],
    advance = { clock$now <- clock$now + op[[2]]; NULL },
    subscribe = broker$subscribe(op[[2]], op[[3]]),
    unsubscribe = broker$unsubscribe(op[[2]]),
    publish = broker$publish(op[[2]], op[[3]]),
    poll = broker$poll(op[[2]], op[[3]]),
    ack = broker$ack(op[[2]], op[[3]]),
    pending_count = broker$pending_count(op[[2]]),
    stop("unknown op ", op[[1]])
  ), error = function(e) "error")
}

for (case in fx$cases) {
  test_that(sprintf("pub/sub fixture: %s", case$name), {
    clock <- new.env()
    clock$now <- 0
    broker <- PubSubBroker$new(case$visibility_timeout_ms, clock = function() clock$now)
    for (i in seq_along(case$ops)) {
      expect_equal(run_pubsub_op(broker, clock, case$ops[[i]]), case$expected[[i]], info = sprintf("op %d", i))
    }
  })
}
