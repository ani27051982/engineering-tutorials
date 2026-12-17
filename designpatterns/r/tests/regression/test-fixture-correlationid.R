# Regression: fixtures/regression/correlationid.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("correlationid")

for (case in fx$validation) {
  test_that(sprintf("correlation id validation fixture: %s", case$name), {
    expect_identical(is_valid_correlation_id(case$value), case$expected)
  })
}

#' Gateway (JSON logs) -> orders (key=value) -> payments (key=value) at a
#' constant clock of 1000, as the contract describes. Lines go to `rec$logs`.
checkout_chain <- function(rec) {
  sink <- function(service, line) rec$logs <- c(rec$logs, paste0(service, "|", line))
  clock <- function() 1000
  payments <- CorrelationMiddleware$new("payments", sequential_ids("pay-"), clock, sink, "kv")$wrap(
    function(request, context) {
      context$log("INFO", "payment captured", list(amount_cents = "1999"))
      service_response(200L, "paid")
    })
  orders <- CorrelationMiddleware$new("orders", sequential_ids("ord-"), clock, sink, "kv")$wrap(
    function(request, context) {
      context$log("INFO", "creating order", list(order_id = "42"))
      context$call(payments, service_request("POST", "/payments"))
      service_response(201L, "order 42")
    })
  CorrelationMiddleware$new("gateway", sequential_ids("gw-"), clock, sink, "json")$wrap(
    function(request, context) {
      context$log("INFO", "request received", list(path = request$path))
      resp <- context$call(orders, service_request("POST", "/orders"))
      context$log("INFO", "request completed", list(status = as.character(resp$status)))
      service_response(resp$status, resp$body)
    })
}

for (case in fx$requests) {
  test_that(sprintf("correlation id request fixture: %s", case$name), {
    rec <- new.env()
    rec$logs <- character()
    resp <- checkout_chain(rec)(service_request("GET", "/checkout", case$headers))
    expect_identical(header_value(resp$headers, CORRELATION_HEADER), case$expected$response_header)
    expect_equal(resp$status, case$expected$status)
    expect_identical(rec$logs, as.character(unlist(case$expected$logs)))
  })
}
