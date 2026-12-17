# Integration: an order saga that is traced, correlated and logged.
#
# The orders service is wrapped by the correlation middleware and runs the
# saga lesson's orchestrator. Every step and every compensation gets a child
# span of the request span and a log line with the correlation id, so a failed
# saga can be investigated from either side: the aggregated logs or the trace
# tree.
#
# Author: Animesh Kumar Dubey

test_that("a failed saga shows its compensation in the logs and the trace", {
  world <- new.env()
  world$now <- 0
  world$stock <- 5
  clock <- function() world$now
  collector <- SpanCollector$new()
  logs <- Aggregator$new()
  tracer <- Tracer$new("orders", clock, SequentialIdGenerator$new(), collector)

  place_order <- function(request, context) {
    root <- tracer$start_span_from_headers("place_order", request$headers)
    # traced() wraps one saga action in a child span plus a log line.
    traced <- function(name, work) {
      function(ctx) {
        span <- tracer$start_span(name, root$context())
        on.exit(span$end())
        world$now <- world$now + 10
        tryCatch(work(), error = function(e) {
          span$set_status("ERROR")
          context$log("ERROR", paste(name, "failed"), list(reason = conditionMessage(e)))
          stop(e)
        })
        context$log("INFO", paste(name, "done"))
      }
    }
    result <- SagaOrchestrator$new(list(
      saga_step("reserve_stock",
                action = traced("reserve_stock", function() world$stock <- world$stock - 1),
                compensate = traced("undo reserve_stock", function() world$stock <- world$stock + 1)),
      saga_step("charge_card", action = traced("charge_card", function() stop("card declined")))
    ))$execute()
    ok <- result$status == "COMPLETED"
    root$set_status(if (ok) "OK" else "ERROR")
    context$log(if (ok) "INFO" else "WARN", paste("saga", result$status),
                list(log = paste(result$log, collapse = ",")))
    root$end()
    service_response(if (ok) 201L else 409L)
  }

  service <- CorrelationMiddleware$new("orders", function() "cid-1", clock,
                                       function(s, line) logs$ingest(s, line))$wrap(place_order)
  resp <- service(service_request("POST", "/orders", list(`X-Correlation-ID` = "order-req-9")))

  expect_equal(resp$status, 409L)
  expect_equal(world$stock, 5)
  hits <- logs$query(log_query(fields = list(correlation_id = "order-req-9")))
  expect_equal(vapply(hits, function(r) r$message, ""),
               c("reserve_stock done", "charge_card failed", "undo reserve_stock done", "saga COMPENSATED"))
  last <- hits[[length(hits)]]
  expect_equal(last$level, "WARN")
  expect_equal(last$fields$log, "do:reserve_stock,fail:charge_card,undo:reserve_stock")
  errors <- logs$query(log_query(min_level = "ERROR"))
  expect_length(errors, 1)
  expect_equal(errors[[1]]$fields$reason, "card declined")

  tree <- build_trace(collector$trace(collector$trace_ids()[[1]]))
  expect_equal(tree$render(), c("orders:place_order 30ms ERROR", "  orders:reserve_stock 10ms",
                                "  orders:charge_card 10ms ERROR", "  orders:undo reserve_stock 10ms"))
})
