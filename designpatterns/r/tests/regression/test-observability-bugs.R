# Named regressions for the observability lessons (distributed tracing, log
# aggregation, correlation id). Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

new_test_tracer <- function() Tracer$new("s", function() 0, SequentialIdGenerator$new(), SpanCollector$new())

test_that("bug: an all-zero trace id glued unrelated requests into one giant trace", {
  header <- paste0("00-", strrep("0", 32), "-00f067aa0ba902b7-01")
  expect_null(parse_traceparent(header))
  span <- new_test_tracer()$start_span_from_headers("x", list(traceparent = header))
  expect_true(is.na(span$parent_id()))
  expect_false(span$trace_id() == strrep("0", 32))
})

test_that("bug: a fresh trace id for every span split one request into many traces", {
  tracer <- new_test_tracer()
  root <- tracer$start_span("root")
  child <- tracer$start_span("a", root$context())
  grandchild <- tracer$start_span("b", child$context())
  expect_equal(grandchild$trace_id(), root$trace_id())
  expect_equal(grandchild$parent_id(), child$span_id())
})

test_that("bug: PCRE `$` let a trailing newline through validation (header and log injection)", {
  # grepl("^...$", perl = TRUE) matches "abc\n"; the lessons anchor with \\z.
  expect_true(grepl("^[a-z]+$", "abc\n", perl = TRUE)) # the trap, demonstrated
  expect_false(is_valid_correlation_id("abc\n"))
  expect_null(parse_traceparent("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\n"))
  expect_null(parse_log_line("s", "ts=1 level=INFO msg=x a\n=b"))
})

test_that("bug: a JSON line with garbage (or a second object) after the object was accepted", {
  agg <- Aggregator$new()
  agg$ingest("orders", '{"ts":1,"level":"INFO","msg":"x"} garbage')
  agg$ingest("orders", '{"ts":1,"level":"INFO","msg":"x"}{"ts":2}')
  expect_equal(agg$dropped_count(), 2L)
  expect_length(agg$records(), 0)
})

test_that("bug: an unstable or locale-dependent sort reordered lines that share a millisecond", {
  agg <- Aggregator$new()
  msgs <- paste0("m", 1:40)
  for (m in msgs) agg$ingest(paste0("svc-", m), paste0("ts=5 level=INFO msg=", m))
  expect_equal(vapply(agg$query(), function(r) r$message, ""), msgs)
  # Fields sort in byte order ("B" before "a"), the same in every locale and language.
  expect_equal(format_key_value_line(1, "INFO", "x", list(a = "1", B = "2")), "ts=1 level=INFO msg=x B=2 a=1")
})

test_that("bug: one malformed line stopped the pipeline instead of being counted", {
  agg <- Aggregator$new()
  expect_false(agg$ingest("orders", '{"ts":1,"level":"INFO","msg":"x"'))
  expect_true(agg$ingest("orders", "ts=2 level=INFO msg=y"))
  expect_equal(agg$dropped_count(), 1L)
  expect_length(agg$records(), 1)
})

test_that("bug: echoing the raw header let a client inject CR/LF into responses and logs", {
  lines <- character()
  h <- CorrelationMiddleware$new("gw", sequential_ids("gw-"), function() 0,
                                 function(s, line) lines <<- c(lines, line))$wrap(
    function(request, context) service_response(200L))
  resp <- h(service_request("GET", "/", list(`X-Correlation-ID` = "x\r\nSet-Cookie: admin=1")))
  expect_equal(header_value(resp$headers, CORRELATION_HEADER), "gw-1")
  expect_length(lines, 1)
  expect_false(any(grepl("Set-Cookie", lines, fixed = TRUE)))
})

test_that("bug: the downstream service generated its own id because the caller forgot the header", {
  seen <- character()
  none <- function(s, l) NULL
  pay <- CorrelationMiddleware$new("pay", sequential_ids("pay-"), function() 0, none)$wrap(
    function(request, context) {
      seen <<- c(seen, context$correlation_id)
      service_response(200L)
    })
  orders <- CorrelationMiddleware$new("orders", sequential_ids("ord-"), function() 0, none)$wrap(
    function(request, context) context$call(pay, service_request("POST", "/pay")))
  orders(service_request("GET", "/", list(`X-Correlation-ID` = "abc")))
  expect_equal(seen, "abc")
})

test_that("bug: only \\n was escaped, so a CR, a terminal escape or U+2028 forged or garbled a key=value line", {
  lines <- character()
  h <- CorrelationMiddleware$new("gw", sequential_ids("gw-"), function() 0,
                                 function(s, line) lines <<- c(lines, line))$wrap(
    function(request, context) {
      context$log("INFO", "ok\rts=1", list(agent = "\u001b[2K\u2028\t", path = "/a\r\n\"\\"))
      service_response(200L)
    })
  h(service_request("GET", "/"))
  expect_equal(lines, 'ts=0 level=INFO msg="ok\\rts=1" agent="\\u001b[2K\\u2028\t" correlation_id=gw-1 path="/a\\r\\n\\"\\\\"')
})
