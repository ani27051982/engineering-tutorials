# Regression: fixtures/regression/logaggregation.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("logaggregation")

#' Sort a named list by name (byte order) so field order does not matter.
by_name <- function(x) if (length(x) == 0) list() else x[order(names(x), method = "radix")]

for (case in fx$parse) {
  test_that(sprintf("log parse fixture: %s", case$name), {
    r <- parse_log_line(case$service, case$line)
    if (is.null(case$expected)) {
      expect_null(r)
    } else {
      want <- case$expected
      expect_false(is.null(r))
      expect_equal(r$timestamp_ms, want$ts)
      expect_identical(r$service, want$service)
      expect_identical(r$level, want$level)
      expect_identical(r$message, want$message)
      expect_identical(by_name(r$fields), by_name(want$fields))
    }
  })
}

for (case in fx$format) {
  test_that(sprintf("log format fixture: %s", case$name), {
    expect_identical(format_json_line(case$ts, case$level, case$message, case$fields), case$json)
    expect_identical(format_key_value_line(case$ts, case$level, case$message, case$fields), case$kv)
  })
}

#' A log_query() from a fixture query object (absent keys are not filtered).
fixture_query <- function(q) {
  log_query(service = q$service, min_level = q$min_level, from_ts = q$from_ts, to_ts = q$to_ts,
            fields = if (is.null(q$fields)) list() else q$fields)
}

for (case in fx$cases) {
  test_that(sprintf("log query fixture: %s", case$name), {
    agg <- Aggregator$new()
    for (l in case$lines) agg$ingest(l[[1]], l[[2]])
    expect_equal(agg$dropped_count(), case$expected_dropped)
    counts <- agg$count_by_level()
    want_counts <- unlist(case$expected_counts)
    expect_equal(counts[names(want_counts)], vapply(want_counts, as.integer, integer(1)))
    expect_setequal(names(counts), names(want_counts))
    for (item in case$queries) {
      if (identical(item$expected, "error")) {
        expect_error(agg$query(fixture_query(item$query)))
        next
      }
      got <- vapply(agg$query(fixture_query(item$query)), function(r) {
        sprintf("%.0f %s %s %s", r$timestamp_ms, r$service, r$level, r$message)
      }, character(1))
      expect_identical(got, as.character(unlist(item$expected)), label = deparse(item$query))
    }
  })
}
