# Unit tests: log aggregation (parsing, formatting, logger, aggregator, queries).
#
# Author: Animesh Kumar Dubey

#' "<ts> <service> <LEVEL> <message>" for each record.
summarise_records <- function(records) {
  vapply(records, function(r) sprintf("%.0f %s %s %s", r$timestamp_ms, r$service, r$level, r$message),
         character(1))
}

test_that("levels parse case-insensitively", {
  expect_equal(parse_log_level("warn"), "WARN")
  expect_equal(parse_log_level("Error"), "ERROR")
  expect_error(parse_log_level("warning"), class = "unknown_level_error")
  expect_error(parse_log_level(NA), class = "unknown_level_error")
})

test_that("a JSON line becomes a record with string fields", {
  r <- parse_log_line("orders", '{"ts":1000,"level":"info","msg":"created","order_id":42,"vip":false,"neg":-7}')
  expect_s3_class(r, "log_record")
  expect_equal(r$timestamp_ms, 1000)
  expect_equal(r$service, "orders")
  expect_equal(r$level, "INFO")
  expect_equal(r$message, "created")
  expect_equal(r$fields, list(order_id = "42", vip = "false", neg = "-7"))
})

test_that("JSON escapes, surrogate pairs and whitespace are handled", {
  r <- parse_log_line("s", ' { "ts" : 7 , "level" : "DEBUG" , "msg" : "a\\nb \\"q\\" \\\\ \\/ \\u00e9 \\ud83d\\ude00" } ')
  expect_equal(r$message, "a\nb \"q\" \\ / \u00e9 \U0001F600")
  # A lone surrogate cannot be stored in a UTF-8 string, so it is dropped.
  expect_equal(parse_log_line("s", '{"ts":1,"level":"INFO","msg":"x\\ud800y"}')$message, "xy")
})

test_that("a duplicated JSON key keeps its last value", {
  r <- parse_log_line("s", '{"ts":1,"level":"INFO","msg":"x","k":"a","ts":2,"k":"b"}')
  expect_equal(r$timestamp_ms, 2)
  expect_equal(r$fields, list(k = "b"))
})

test_that("JSON lines that break the contract are rejected", {
  bad <- c('{"ts":1,"level":"INFO","msg":"x","r":0.5}', '{"ts":1,"level":"INFO","msg":"x","r":1e3}',
           '{"ts":1,"level":"INFO","msg":"x","r":null}', '{"ts":1,"level":"INFO","msg":"x","r":[1]}',
           '{"ts":1,"level":"INFO","msg":"x","r":{}}', '{"ts":"1","level":"INFO","msg":"x"}',
           '{"ts":1,"level":"INFO","msg":5}', '{"ts":1,"level":true,"msg":"x"}',
           '{"ts":-1,"level":"INFO","msg":"x"}', '{"ts":01,"level":"INFO","msg":"x"}',
           '{"ts":1,"level":"INFO","msg":"x",}', '{"ts":1,"level":"INFO","msg":"x"} extra',
           '{"ts":1,"level":"INFO","msg":"x"', '{"ts":1,"level":"INFO","msg":"tab\there"}',
           '{"ts":1,"level":"INFO","msg":"\\q"}', '{"ts":1,"level":"INFO","msg":"x","b":tru}',
           '{"ts":1234567890123456789,"level":"INFO","msg":"x"}', '{"level":"INFO","msg":"x"}', '{}')
  for (line in bad) expect_null(parse_log_line("s", line), label = line)
  expect_equal(parse_log_line("s", '{"ts":123456789012345678,"level":"INFO","msg":"x"}')$timestamp_ms,
               123456789012345678)
})

test_that("a key=value line becomes the same shape", {
  r <- parse_log_line("pay", 'ts=1005 level=warn msg="card \\"retry\\" needed\\n" attempt=2 path=/pay?x=1 empty=')
  expect_equal(r$level, "WARN")
  expect_equal(r$message, "card \"retry\" needed\n")
  expect_equal(r$fields, list(attempt = "2", path = "/pay?x=1", empty = ""))
  expect_equal(parse_log_line("s", "  ts=1   level=INFO msg=x\ttab \r\n")$fields, list())
  expect_equal(parse_log_line("s", "  ts=1   level=INFO msg=x\ttab \r\n")$message, "x\ttab")
})

test_that("key=value lines that break the contract are rejected", {
  bad <- c("ts=1 level=INFO", "ts=1 level=INFO msg=x oops", 'ts=1 level=INFO msg="never closed',
           'ts=1 level=INFO msg="a"b', 'ts=1 level=INFO msg="bad \\t escape"', "ts=-5 level=INFO msg=x",
           "ts=1 level=INFO msg=x 1key=v", "ts=1 level=INFO msg=a\"b", "ts=1.5 level=INFO msg=x",
           "ts=1 level=warning msg=x", "   ", "")
  for (line in bad) expect_null(parse_log_line("s", line), label = line)
})

test_that("formatters sort fields, escape and round-trip", {
  fields <- list(z = "last", a = "x y", q = 'say "hi"', e = "")
  json <- format_json_line(1000, "info", "line1\nline2\t\001", fields)
  expect_equal(json, paste0('{"ts":1000,"level":"INFO","msg":"line1\\nline2\\t\\u0001",',
                            '"a":"x y","e":"","q":"say \\"hi\\"","z":"last"}'))
  kv <- format_key_value_line(1000, "WARN", "a=b \\ c", fields)
  expect_equal(kv, 'ts=1000 level=WARN msg="a=b \\\\ c" a="x y" e="" q="say \\"hi\\"" z=last')
  for (line in c(json, kv)) {
    r <- parse_log_line("s", line)
    expect_equal(r$fields[order(names(r$fields))], fields[order(names(fields))])
  }
  expect_equal(format_key_value_line(1e15, "DEBUG", "big"), "ts=1000000000000000 level=DEBUG msg=big")
  expect_error(format_json_line(1, "TRACE", "x"), class = "unknown_level_error")
})

test_that("ServiceLogger writes through the sink in its format", {
  lines <- character()
  sink <- function(service, line) lines <<- c(lines, paste0(service, "|", line))
  ServiceLogger$new("orders", "json", function() 5, sink)$log("info", "hi", list(k = "v"))
  out <- ServiceLogger$new("pay", "kv", function() 6, sink)$log("ERROR", "boom")
  expect_equal(out, "ts=6 level=ERROR msg=boom")
  expect_equal(lines, c('orders|{"ts":5,"level":"INFO","msg":"hi","k":"v"}', "pay|ts=6 level=ERROR msg=boom"))
  expect_error(ServiceLogger$new("x", "xml", function() 0, sink), class = "unknown_format_error")
})

test_that("ingest counts dropped lines and keeps arrival order", {
  agg <- Aggregator$new()
  expect_true(agg$ingest("a", "ts=2 level=INFO msg=first"))
  expect_false(agg$ingest("a", "garbage"))
  expect_true(agg$ingest("b", '{"ts":1,"level":"INFO","msg":"second"}'))
  expect_false(agg$ingest("b", NA_character_))
  expect_equal(agg$dropped_count(), 2L)
  expect_equal(vapply(agg$records(), function(r) r$message, ""), c("first", "second"))
})

test_that("query filters combine with AND and sort by time", {
  agg <- Aggregator$new()
  agg$ingest("orders", '{"ts":30,"level":"WARN","msg":"late","cid":"c1"}')
  agg$ingest("pay", "ts=10 level=ERROR msg=declined cid=c1")
  agg$ingest("orders", "ts=20 level=DEBUG msg=debug cid=c2")
  agg$ingest("orders", "ts=10 level=INFO msg=created cid=c1")
  expect_equal(summarise_records(agg$query()),
               c("10 pay ERROR declined", "10 orders INFO created", "20 orders DEBUG debug", "30 orders WARN late"))
  expect_equal(summarise_records(agg$query(log_query(service = "orders", min_level = "info", fields = list(cid = "c1")))),
               c("10 orders INFO created", "30 orders WARN late"))
  expect_equal(summarise_records(agg$query(log_query(from_ts = 10, to_ts = 30))),
               c("10 pay ERROR declined", "10 orders INFO created", "20 orders DEBUG debug"))
  expect_length(agg$query(log_query(from_ts = 20, to_ts = 20)), 0)
  expect_length(agg$query(log_query(fields = list(cid = "c9"))), 0)
})

test_that("invalid queries are errors", {
  agg <- Aggregator$new()
  expect_error(agg$query(log_query(min_level = "TRACE")), class = "unknown_level_error")
  expect_error(agg$query(log_query(from_ts = 10, to_ts = 5)), class = "invalid_query_error")
  expect_error(agg$count_by_level(log_query(min_level = "x")), class = "unknown_level_error")
})

test_that("count_by_level includes zero counts", {
  agg <- Aggregator$new()
  expect_equal(agg$count_by_level(), c(DEBUG = 0L, INFO = 0L, WARN = 0L, ERROR = 0L))
  agg$ingest("a", "ts=1 level=ERROR msg=x")
  agg$ingest("b", "ts=2 level=error msg=y")
  agg$ingest("b", "ts=3 level=INFO msg=z")
  expect_equal(agg$count_by_level(), c(DEBUG = 0L, INFO = 1L, WARN = 0L, ERROR = 2L))
  expect_equal(agg$count_by_level(log_query(service = "b"))[["ERROR"]], 1L)
})
