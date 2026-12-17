# Unit tests: correlation id middleware.
#
# Author: Animesh Kumar Dubey

#' A sink that records "<service>|<line>" into the returned environment.
recording_sink <- function() {
  rec <- new.env()
  rec$lines <- character()
  rec$sink <- function(service, line) rec$lines <- c(rec$lines, paste0(service, "|", line))
  rec
}

#' Middleware for `service` with ids prefix1, prefix2, ... and a clock at 1000.
middleware <- function(service, prefix, rec, log_format = "kv") {
  CorrelationMiddleware$new(service, sequential_ids(prefix), function() 1000, rec$sink, log_format)
}

ok_handler <- function(request, context) service_response(200L)

test_that("validation accepts 1 to 64 safe characters only", {
  for (v in c("abc", "req_1.a-B", strrep("a", 64))) expect_true(is_valid_correlation_id(v), label = v)
  for (v in list("", strrep("a", 65), "has space", "a;b", "abc\r\nX: y", "abc\n", "caf\u00e9", NA, NULL, 42,
                 c("a", "b"))) {
    expect_false(is_valid_correlation_id(v), label = format(v))
  }
})

test_that("sequential ids count from one per generator", {
  a <- sequential_ids("gw-")
  b <- sequential_ids("gw-")
  expect_equal(c(a(), a(), b()), c("gw-1", "gw-2", "gw-1"))
})

test_that("header helpers ignore case and keep one copy", {
  h <- with_header(list(`x-correlation-id` = "old", Accept = "*/*"), CORRELATION_HEADER, "new")
  expect_equal(h, list(Accept = "*/*", `X-Correlation-ID` = "new"))
  expect_equal(header_value(h, "x-CORRELATION-id"), "new")
  expect_null(header_value(list(), "x"))
  expect_equal(with_header(NULL, "a", "b"), list(a = "b"))
})

test_that("a missing header gets a generated id echoed in the response", {
  rec <- recording_sink()
  h <- middleware("gw", "gw-", rec)$wrap(ok_handler)
  resp <- h(service_request("GET", "/"))
  expect_equal(header_value(resp$headers, CORRELATION_HEADER), "gw-1")
  expect_equal(resp$status, 200L)
  expect_length(rec$lines, 0) # a missing header is normal: no warning
})

test_that("a valid header is reused case-insensitively and echoed once", {
  rec <- recording_sink()
  h <- middleware("gw", "gw-", rec)$wrap(function(request, context) {
    service_response(200L, headers = list(`x-correlation-id` = "handler-set"))
  })
  resp <- h(service_request("GET", "/", list(`x-CORRELATION-id` = "abc-123")))
  expect_equal(resp$headers, list(`X-Correlation-ID` = "abc-123"))
})

test_that("an invalid header is replaced and a warning logged without the bad value", {
  rec <- recording_sink()
  h <- middleware("gw", "gw-", rec)$wrap(ok_handler)
  for (bad in c("", "has space", strrep("x", 65), "evil\r\nX-Admin: true")) {
    rec$lines <- character()
    resp <- h(service_request("GET", "/", list(`X-Correlation-ID` = bad)))
    id <- header_value(resp$headers, CORRELATION_HEADER)
    expect_match(id, "^gw-[0-9]+$")
    expect_equal(rec$lines,
                 sprintf('gw|ts=1000 level=WARN msg="invalid correlation id replaced" correlation_id=%s', id))
  }
})

test_that("the handler sees the id in its request headers and context", {
  rec <- recording_sink()
  seen <- NULL
  h <- middleware("gw", "gw-", rec)$wrap(function(request, context) {
    expect_equal(context$correlation_id, "abc")
    expect_equal(context$service, "gw")
    expect_error(context$correlation_id <- "other") # the id is fixed for the request
    seen <<- request$headers
    service_response(200L)
  })
  h(service_request("GET", "/", list(`X-CORRELATION-ID` = "abc", Accept = "*/*")))
  expect_equal(seen, list(Accept = "*/*", `X-Correlation-ID` = "abc"))
})

test_that("a downstream call carries the same id", {
  rec <- recording_sink()
  pay <- middleware("payments", "pay-", rec)$wrap(function(request, context) {
    context$log("INFO", "paid")
    service_response(200L)
  })
  orders <- middleware("orders", "ord-", rec, "json")$wrap(function(request, context) {
    out <- context$outgoing(service_request("POST", "/pay", list(`x-correlation-id` = "stale")))
    expect_equal(out$headers, list(`X-Correlation-ID` = context$correlation_id))
    context$call(pay, service_request("POST", "/pay"))
  })
  orders(service_request("GET", "/"))
  expect_equal(rec$lines, "payments|ts=1000 level=INFO msg=paid correlation_id=ord-1")
})

test_that("log overrides a correlation_id field and rejects unknown levels", {
  rec <- recording_sink()
  h <- middleware("gw", "gw-", rec, "json")$wrap(function(request, context) {
    line <- context$log("info", "hi", list(correlation_id = "forged", b = 2L))
    expect_equal(line, '{"ts":1000,"level":"INFO","msg":"hi","b":"2","correlation_id":"gw-1"}')
    expect_error(context$log("TRACE", "nope"), class = "unknown_level_error")
    service_response(204L)
  })
  h(service_request("GET", "/"))
  expect_equal(rec$lines, 'gw|{"ts":1000,"level":"INFO","msg":"hi","b":"2","correlation_id":"gw-1"}')
})

test_that("an unknown log format is rejected", {
  expect_error(CorrelationMiddleware$new("x", sequential_ids("x"), function() 0, function(s, l) NULL, "xml"),
               class = "unknown_format_error")
})
