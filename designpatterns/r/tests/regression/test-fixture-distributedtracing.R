# Regression: fixtures/regression/distributedtracing.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("distributedtracing")

for (case in fx$traceparent) {
  test_that(sprintf("traceparent fixture: %s", case$name), {
    ctx <- parse_traceparent(case$header)
    got <- if (is.null(ctx)) NULL else format_traceparent(ctx)
    expect_identical(got, case$expected)
  })
}

#' "<span id> <parent id or -> <service>:<name> <start>..<end> <STATUS>" plus
#' " k=v" per attribute, sorted by key.
collected_line <- function(s) {
  line <- sprintf("%s %s %s:%s %.0f..%.0f %s", s$span_id, if (is.na(s$parent_id)) "-" else s$parent_id,
                  s$service, s$name, s$start_ms, s$end_ms, s$status)
  if (length(s$attributes) == 0) return(line)
  keys <- sort(names(s$attributes), method = "radix")
  paste0(line, paste0(" ", keys, "=", unlist(s$attributes[keys]), collapse = ""))
}

#' "service:name" for each node of the critical path.
path_names <- function(tree) {
  vapply(tree$critical_path(), function(n) paste0(n$span$service, ":", n$span$name), character(1))
}

#' NULL on success, "error" when `expr` fails.
error_or_null <- function(expr) tryCatch({ expr; NULL }, error = function(e) "error")

#' Run one fixture script in a fresh world and return each op's result.
run_script <- function(ops) {
  w <- new.env()
  w$now <- 0
  ids <- SequentialIdGenerator$new()
  collector <- SpanCollector$new()
  tracers <- list()
  spans <- list()
  tracer <- function(service) {
    if (is.null(tracers[[service]])) tracers[[service]] <<- Tracer$new(service, function() w$now, ids, collector)
    tracers[[service]]
  }
  started <- function(handle, span) {
    spans[[handle]] <<- span
    format_traceparent(span$context())
  }
  tree_of <- function(handle) build_trace(collector$trace(spans[[handle]]$trace_id()))
  lapply(ops, function(op) {
    switch(op[[1]],
      advance = { w$now <- w$now + op[[2]]; NULL },
      start = started(op[[2]], tracer(op[[3]])$start_span(
        op[[4]], if (is.null(op[[5]])) NULL else spans[[op[[5]]]]$context())),
      start_via_header = started(op[[2]], tracer(op[[3]])$start_span_from_headers(
        op[[4]], inject(spans[[op[[5]]]]$context(), list()))),
      start_from_header = started(op[[2]], tracer(op[[3]])$start_span_from_headers(
        op[[4]], if (is.null(op[[5]])) list() else list(traceparent = op[[5]]))),
      attr = error_or_null(spans[[op[[2]]]]$set_attribute(op[[3]], op[[4]])),
      status = error_or_null(spans[[op[[2]]]]$set_status(op[[3]])),
      end = error_or_null(spans[[op[[2]]]]$end()),
      collected = vapply(collector$spans(), collected_line, character(1)),
      tree = tree_of(op[[2]])$render(),
      critical_path = path_names(tree_of(op[[2]])),
      stop("unknown op ", op[[1]])
    )
  })
}

for (case in fx$scripts) {
  test_that(sprintf("tracing script fixture: %s", case$name), {
    got <- run_script(case$ops)
    for (i in seq_along(case$ops)) {
      want <- case$expected[[i]]
      if (is.list(want)) want <- as.character(unlist(want))
      expect_identical(got[[i]], want, label = sprintf("op %d (%s)", i, case$ops[[i]][[1]]))
    }
  })
}

for (case in fx$trees) {
  test_that(sprintf("trace tree fixture: %s", case$name), {
    spans <- lapply(case$spans, function(s) {
      span_data(s$trace_id, s$span_id, s$parent_id, s$name, s$service, s$start_ms, s$end_ms, s$status)
    })
    if (identical(case$expected, "error")) {
      expect_error(build_trace(spans), class = "trace_error")
    } else {
      tree <- build_trace(spans)
      expect_identical(tree$render(), as.character(unlist(case$expected$tree)))
      expect_identical(path_names(tree), as.character(unlist(case$expected$critical_path)))
    }
  })
}
