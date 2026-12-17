# Unit tests: distributed tracing (spans, traceparent, collector, trace tree).
#
# Author: Animesh Kumar Dubey

#' A tracing world: one manual clock, shared ids and collector.
tracing_world <- function() {
  w <- new.env()
  w$now <- 0
  w$ids <- SequentialIdGenerator$new()
  w$collector <- SpanCollector$new()
  w$tracer <- function(service) Tracer$new(service, function() w$now, w$ids, w$collector)
  w
}

#' A finished span for build_trace() tests.
done_span <- function(id, parent, start, end, status = "OK", name = id, service = "svc", trace = "t1") {
  span_data(trace, id, parent, name, service, start, end, status)
}

test_that("sequential ids have W3C lengths and start at 1", {
  ids <- SequentialIdGenerator$new()
  expect_equal(ids$next_trace_id(), paste0(strrep("0", 31), "1"))
  expect_equal(ids$next_span_id(), "0000000000000001")
  expect_equal(ids$next_span_id(), "0000000000000002")
  expect_equal(ids$next_trace_id(), paste0(strrep("0", 31), "2"))
  for (i in 1:13) ids$next_span_id()
  expect_equal(ids$next_span_id(), "0000000000000010") # 16 in hex
})

test_that("root span starts a new sampled trace", {
  w <- tracing_world()
  s <- w$tracer("gateway")$start_span("GET /checkout")
  expect_equal(format_traceparent(s$context()),
               "00-00000000000000000000000000000001-0000000000000001-01")
  expect_true(is.na(s$parent_id()))
  expect_equal(s$status(), "UNSET")
  expect_equal(s$name(), "GET /checkout")
})

test_that("child span joins the parent trace", {
  w <- tracing_world()
  root <- w$tracer("gateway")$start_span("root")
  child <- w$tracer("orders")$start_span("child", root$context())
  expect_equal(child$trace_id(), root$trace_id())
  expect_equal(child$parent_id(), root$span_id())
  expect_equal(child$span_id(), "0000000000000002")
})

test_that("end exports a copy with duration, attributes and status", {
  w <- tracing_world()
  s <- w$tracer("gateway")$start_span("op")
  w$now <- 25
  s$set_attribute("http.method", "GET")$set_attribute("http.method", "POST")
  s$set_status("OK")
  data <- s$end()
  expect_s3_class(data, "span_data")
  expect_equal(c(data$start_ms, data$end_ms, span_duration_ms(data)), c(0, 25, 25))
  expect_equal(data$attributes, list(http.method = "POST"))
  expect_equal(data$service, "gateway")
  expect_equal(w$collector$spans(), list(data))
})

test_that("ended span rejects changes and a second end", {
  w <- tracing_world()
  s <- w$tracer("a")$start_span("op")
  s$end()
  expect_error(s$end(), class = "span_ended_error")
  expect_error(s$set_attribute("k", "v"), class = "span_ended_error")
  expect_error(s$set_status("OK"), class = "span_ended_error")
  expect_length(w$collector$spans(), 1)
})

test_that("unknown status is rejected", {
  s <- tracing_world()$tracer("a")$start_span("op")
  expect_error(s$set_status("BROKEN"), class = "unknown_status_error")
  expect_error(s$set_status("ok"), class = "unknown_status_error")
  expect_equal(s$status(), "UNSET")
})

test_that("parse_traceparent accepts only strict version 00", {
  good <- "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
  ctx <- parse_traceparent(good)
  expect_equal(ctx$trace_id, "4bf92f3577b34da6a3ce929d0e0e4736")
  expect_equal(ctx$span_id, "00f067aa0ba902b7")
  expect_true(ctx$sampled)
  bad <- c(toupper(good), sub("^00", "01", good), sub("^00", "ff", good), paste0(good, "-x"),
           paste0(" ", good), paste0(good, "\n"), sub("4bf9", "4bfg", good),
           "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
           "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01", "", NA)
  for (b in bad) expect_null(parse_traceparent(b), label = b)
  expect_null(parse_traceparent(NULL))
})

test_that("format and parse round-trip and other flag bits are dropped", {
  ctx <- parse_traceparent("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-03")
  expect_equal(format_traceparent(ctx), "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
  ctx <- parse_traceparent("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-02")
  expect_false(ctx$sampled)
  expect_equal(format_traceparent(ctx), "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00")
})

test_that("inject replaces an other-cased header and extract ignores case", {
  ctx <- span_context("4bf92f3577b34da6a3ce929d0e0e4736", "00f067aa0ba902b7")
  headers <- inject(ctx, list(TraceParent = "stale", accept = "*/*"))
  expect_equal(names(headers), c("accept", "traceparent"))
  expect_equal(extract(list(TRACEPARENT = headers$traceparent)), ctx)
  expect_null(extract(list()))
  expect_null(extract(list(traceparent = "garbage")))
})

test_that("start_span_from_headers continues a valid trace or restarts", {
  w <- tracing_world()
  tracer <- w$tracer("orders")
  s <- tracer$start_span_from_headers("op", list(
    traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"))
  expect_equal(s$trace_id(), "4bf92f3577b34da6a3ce929d0e0e4736")
  expect_equal(s$parent_id(), "00f067aa0ba902b7")
  fresh <- tracer$start_span_from_headers("op", list(traceparent = "nope"))
  expect_true(is.na(fresh$parent_id()))
  expect_equal(fresh$trace_id(), paste0(strrep("0", 31), "1"))
})

test_that("unsampled span propagates but is not exported", {
  w <- tracing_world()
  tracer <- w$tracer("orders")
  s <- tracer$start_span_from_headers("op", list(
    traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00"))
  child <- tracer$start_span("child", s$context())
  expect_false(child$context()$sampled)
  child$end()
  data <- s$end()
  expect_s3_class(data, "span_data")
  expect_length(w$collector$spans(), 0)
})

test_that("collector groups spans by trace in first-seen order", {
  col <- SpanCollector$new()
  col$export(done_span("a", NA, 0, 1, trace = "t2"))
  col$export(done_span("b", NA, 0, 1, trace = "t1"))
  col$export(done_span("c", "a", 0, 1, trace = "t2"))
  expect_equal(col$trace_ids(), c("t2", "t1"))
  expect_equal(vapply(col$trace("t2"), function(s) s$span_id, ""), c("a", "c"))
  expect_equal(SpanCollector$new()$trace_ids(), character())
})

test_that("build_trace nests children in start order and marks errors", {
  tree <- build_trace(list(
    done_span("c", "a", 20, 25, "ERROR", service = "pay"),
    done_span("a", NA, 0, 40, service = "gw"),
    done_span("b", "a", 5, 30, service = "orders"),
    done_span("d", "b", 6, 10, service = "db")
  ))
  expect_equal(tree$render(), c("gw:a 40ms", "  orders:b 25ms", "    db:d 4ms", "  pay:c 5ms ERROR"))
  path <- vapply(tree$critical_path(), function(n) n$span$span_id, "")
  expect_equal(path, c("a", "b", "d"))
  expect_equal(tree$roots()[[1]]$duration_ms, 40)
})

test_that("critical path ties keep the earlier child", {
  tree <- build_trace(list(done_span("r", NA, 0, 10), done_span("x", "r", 1, 5), done_span("y", "r", 2, 5)))
  expect_equal(vapply(tree$critical_path(), function(n) n$span$span_id, ""), c("r", "x"))
})

test_that("equal start times are ordered by span id in byte order", {
  tree <- build_trace(list(done_span("r", NA, 0, 9), done_span("b", "r", 1, 2), done_span("B", "r", 1, 2), done_span("a", "r", 1, 2)))
  expect_equal(tree$render(), c("svc:r 9ms", "  svc:B 1ms", "  svc:a 1ms", "  svc:b 1ms"))
})

test_that("an orphan becomes an extra root", {
  tree <- build_trace(list(done_span("late", "missing", 5, 9), done_span("r", NA, 0, 20)))
  expect_equal(tree$render(), c("svc:r 20ms", "svc:late 4ms"))
})

test_that("build_trace rejects bad input", {
  expect_error(build_trace(list()), class = "trace_error")
  expect_error(build_trace(list(done_span("a", NA, 0, 1), done_span("b", NA, 0, 1, trace = "t2"))), class = "trace_error")
  expect_error(build_trace(list(done_span("a", NA, 0, 1), done_span("a", NA, 0, 1))), class = "trace_error")
  expect_error(build_trace(list(done_span("r", NA, 0, 1), done_span("x", "y", 0, 1), done_span("y", "x", 0, 1))),
               class = "trace_error")
})
