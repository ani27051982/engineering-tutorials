# Integration: correlation id + trace context + log aggregation across three
# in-process services.
#
# One checkout request goes gateway -> orders -> payments. Every service is
# wrapped by the correlation middleware, opens a span from the incoming
# traceparent and logs through its request context into one Aggregator (the
# gateway and payments write JSON, orders writes key=value). The logs are then
# queried by correlation id and by trace id, and the rebuilt trace tree must
# match the call graph.
#
# Author: Animesh Kumar Dubey

#' Three wrapped services sharing one clock, one collector and one aggregator.
#' @return Environment with `gateway`, `collector`, `logs`.
observed_shop <- function(payment_declined = FALSE) {
  shop <- new.env()
  shop$now <- 1000
  shop$collector <- SpanCollector$new()
  shop$logs <- Aggregator$new()
  clock <- function() shop$now
  ids <- SequentialIdGenerator$new()
  cids <- sequential_ids("cid-")
  sink <- function(service, line) shop$logs$ingest(service, line)
  tracer <- function(service) Tracer$new(service, clock, ids, shop$collector)
  middleware <- function(service, fmt) CorrelationMiddleware$new(service, cids, clock, sink, fmt)
  pay_tracer <- tracer("payments")
  order_tracer <- tracer("orders")
  gw_tracer <- tracer("gateway")

  payments <- middleware("payments", "json")$wrap(function(request, context) {
    span <- pay_tracer$start_span_from_headers("POST /payments", request$headers)
    on.exit(span$end()) # on.exit also covers the error path
    shop$now <- shop$now + 30
    if (payment_declined) {
      span$set_status("ERROR")
      context$log("ERROR", "card declined", list(trace_id = span$trace_id()))
      return(service_response(402L, "declined"))
    }
    span$set_status("OK")
    context$log("INFO", "payment captured", list(trace_id = span$trace_id(), amount_cents = "1999"))
    service_response(200L, "paid")
  })

  orders <- middleware("orders", "kv")$wrap(function(request, context) {
    span <- order_tracer$start_span_from_headers("POST /orders", request$headers)
    on.exit(span$end())
    shop$now <- shop$now + 5
    fields <- list(trace_id = span$trace_id(), order_id = "42")
    context$log("INFO", "creating order", fields)
    paid <- context$call(payments, service_request("POST", "/payments", inject(span$context())))
    shop$now <- shop$now + 2
    if (paid$status != 200L) {
      context$log("WARN", "order cancelled", fields)
      return(service_response(409L))
    }
    service_response(201L)
  })

  shop$gateway <- middleware("gateway", "json")$wrap(function(request, context) {
    span <- gw_tracer$start_span_from_headers("GET /checkout", request$headers)
    on.exit(span$end())
    context$log("INFO", "request received", list(trace_id = span$trace_id(), path = request$path))
    shop$now <- shop$now + 1
    resp <- context$call(orders, service_request("POST", "/orders", inject(span$context())))
    shop$now <- shop$now + 1
    context$log("INFO", "request completed", list(trace_id = span$trace_id(), status = as.character(resp$status)))
    service_response(resp$status)
  })
  shop
}

#' "<ts> <service> <LEVEL> <message>" for each matching record.
shop_query <- function(shop, q) {
  vapply(shop$logs$query(q), function(r) sprintf("%.0f %s %s %s", r$timestamp_ms, r$service, r$level, r$message),
         character(1))
}

test_that("one id and one trace follow the request through three services", {
  shop <- observed_shop()
  resp <- shop$gateway(service_request("GET", "/checkout"))
  expect_equal(resp$status, 201L)
  id <- header_value(resp$headers, CORRELATION_HEADER)
  expect_equal(id, "cid-1") # generated once at the edge, reused downstream

  by_id <- shop_query(shop, log_query(fields = list(correlation_id = id)))
  expect_equal(by_id, c("1000 gateway INFO request received", "1006 orders INFO creating order",
                        "1036 payments INFO payment captured", "1039 gateway INFO request completed"))
  expect_equal(shop$logs$dropped_count(), 0L)

  # The logs carry the trace id too, so logs and traces can be joined.
  trace_ids <- shop$collector$trace_ids()
  expect_length(trace_ids, 1)
  expect_equal(shop_query(shop, log_query(fields = list(trace_id = trace_ids))), by_id)

  tree <- build_trace(shop$collector$trace(trace_ids))
  expect_equal(tree$render(), c("gateway:GET /checkout 39ms", "  orders:POST /orders 37ms",
                                "    payments:POST /payments 30ms"))
  expect_equal(vapply(tree$critical_path(), function(n) n$span$service, ""), c("gateway", "orders", "payments"))
})

test_that("client-supplied ids are continued and requests stay separate", {
  shop <- observed_shop()
  client_trace <- "4bf92f3577b34da6a3ce929d0e0e4736"
  shop$gateway(service_request("GET", "/checkout", list(
    `x-correlation-id` = "client-7", traceparent = paste0("00-", client_trace, "-00f067aa0ba902b7-01"))))
  shop$gateway(service_request("GET", "/checkout"))

  expect_equal(shop$collector$trace_ids(), c(client_trace, paste0(strrep("0", 31), "1")))
  # The root's parent is the client's span, which was not collected here.
  root <- build_trace(shop$collector$trace(client_trace))$roots()[[1]]
  expect_equal(root$span$parent_id, "00f067aa0ba902b7")
  for (id in c("client-7", "cid-1")) {
    expect_length(shop_query(shop, log_query(fields = list(correlation_id = id))), 4)
  }
})

test_that("a declined payment is found by level and marked in the trace", {
  shop <- observed_shop(payment_declined = TRUE)
  resp <- shop$gateway(service_request("GET", "/checkout", list(`X-Correlation-ID` = "bad id with spaces")))
  expect_equal(resp$status, 409L)
  id <- header_value(resp$headers, CORRELATION_HEADER)
  by_id <- log_query(fields = list(correlation_id = id))

  problems <- shop_query(shop, log_query(min_level = "WARN", fields = list(correlation_id = id)))
  expect_equal(problems, c("1000 gateway WARN invalid correlation id replaced",
                           "1036 payments ERROR card declined", "1038 orders WARN order cancelled"))
  counts <- shop$logs$count_by_level(by_id)
  expect_equal(counts[c("ERROR", "WARN")], c(ERROR = 1L, WARN = 2L))
  lines <- build_trace(shop$collector$trace(shop$collector$trace_ids()[[1]]))$render()
  expect_equal(lines[[length(lines)]], "    payments:POST /payments 30ms ERROR")
})
