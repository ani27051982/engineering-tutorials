# Distributed tracing: follow one request through many services.
#
# Every unit of work is a SPAN (trace id, span id, parent id, name, service,
# start/end time, attributes, status). All spans of one request share a TRACE
# ID; each span points at its parent, so the spans form a tree. Services pass
# the current position in that tree to each other in the W3C `traceparent`
# header: "00-<32 hex trace id>-<16 hex span id>-<2 hex flags>".
#
# Finished spans are exported to a SpanCollector. build_trace() puts one trace
# back together as a tree, with durations and the critical path (the chain of
# calls that finished last).
#
# Time comes from an injected clock (whole milliseconds) and ids from an
# injected generator, so every test is deterministic. Behaviour matches
# fixtures/regression/distributedtracing.json; the rules are in
# designpatterns/contracts/microservices_observability.md.
#
# R notes: headers are named lists (as in the apigateway lesson); a root
# span's parent id is NA_character_; errors are conditions of class
# `span_ended_error`, `unknown_status_error` or `trace_error`.
#
# Author: Animesh Kumar Dubey

#' Name of the W3C trace-context header (compared case-insensitively).
TRACEPARENT_HEADER <- "traceparent"

#' The three span statuses; a new span is "UNSET".
SPAN_STATUSES <- c("UNSET", "OK", "ERROR")

#' The part of a span that crosses process boundaries.
#'
#' @param trace_id 32 lower-case hex characters.
#' @param span_id 16 lower-case hex characters.
#' @param sampled Whether spans of this trace are recorded.
#' @return A list of class `span_context`.
span_context <- function(trace_id, span_id, sampled = TRUE) {
  structure(list(trace_id = trace_id, span_id = span_id, sampled = isTRUE(sampled)),
            class = "span_context")
}

#' Left-pad the hex form of a whole number with zeros.
#'
#' @param n Non-negative whole number.
#' @param width Total number of hex digits.
#' @return Character string.
.trace_hex <- function(n, width) {
  digits <- character()
  repeat {
    digits <- c(c(0:9, letters[1:6])[n %% 16 + 1], digits)
    n <- n %/% 16
    if (n == 0) break
  }
  paste0(strrep("0", max(0, width - length(digits))), paste(digits, collapse = ""))
}

#' Deterministic ids: trace ids 1, 2, ... as 32 hex digits and span ids
#' 1, 2, ... as 16, from two independent counters.
#'
#' Starting at 1 matters: an all-zero id is invalid in `traceparent`. Any
#' object with `next_trace_id()` and `next_span_id()` methods can replace it
#' (random ids in production).
SequentialIdGenerator <- R6::R6Class(
  "SequentialIdGenerator",
  public = list(
    #' @description Next trace id.
    #' @return 32 lower-case hex characters.
    next_trace_id = function() {
      private$traces <- private$traces + 1
      .trace_hex(private$traces, 32)
    },

    #' @description Next span id.
    #' @return 16 lower-case hex characters.
    next_span_id = function() {
      private$spans <- private$spans + 1
      .trace_hex(private$spans, 16)
    }
  ),
  private = list(traces = 0, spans = 0)
)

#' A finished span: what a collector stores.
#'
#' @param trace_id,span_id Ids.
#' @param parent_id Parent span id; NA (or NULL) for a root.
#' @param name Operation name, e.g. "POST /orders".
#' @param service The service that did the work.
#' @param start_ms,end_ms Times in milliseconds.
#' @param status "UNSET", "OK" or "ERROR".
#' @param attributes Named list of strings.
#' @return A list of class `span_data`.
span_data <- function(trace_id, span_id, parent_id, name, service, start_ms, end_ms,
                      status = "UNSET", attributes = list()) {
  structure(list(trace_id = trace_id, span_id = span_id,
                 parent_id = if (length(parent_id) == 0 || is.na(parent_id)) NA_character_ else parent_id,
                 name = name, service = service, start_ms = start_ms, end_ms = end_ms,
                 status = status, attributes = attributes),
            class = "span_data")
}

#' Duration of a finished span.
#'
#' @param span A `span_data`.
#' @return end_ms - start_ms.
span_duration_ms <- function(span) span$end_ms - span$start_ms

#' In-memory stand-in for a tracing back end (Jaeger, Zipkin, Tempo...).
SpanCollector <- R6::R6Class(
  "SpanCollector",
  public = list(
    #' @description Receive one finished span.
    #' @param span A `span_data`.
    export = function(span) {
      private$items[[length(private$items) + 1]] <- span
      invisible(self)
    },

    #' @description Every span received, in arrival order (children usually end first).
    #' @return List of `span_data`.
    spans = function() private$items,

    #' @description The spans of one trace, in arrival order.
    #' @param trace_id Trace id.
    #' @return List of `span_data`.
    trace = function(trace_id) Filter(function(s) s$trace_id == trace_id, private$items),

    #' @description Distinct trace ids in the order they were first seen.
    #' @return Character vector.
    trace_ids = function() unique(vapply(private$items, function(s) s$trace_id, character(1)))
  ),
  private = list(items = list())
)

#' A span in progress. Create it with Tracer$start_span().
Span <- R6::R6Class(
  "Span",
  public = list(
    #' @description Internal: use Tracer$start_span() instead.
    #' @param context span_context of this span.
    #' @param parent_id Parent span id or NA_character_.
    #' @param name Operation name.
    #' @param service Service name.
    #' @param clock function() returning milliseconds.
    #' @param collector SpanCollector.
    initialize = function(context, parent_id, name, service, clock, collector) {
      private$ctx <- context
      private$parent <- parent_id
      private$span_name <- name
      private$service <- service
      private$clock <- clock
      private$collector <- collector
      private$start_ms <- clock()
    },

    #' @description What to propagate to a child or to another service.
    #' @return span_context.
    context = function() private$ctx,

    #' @description The trace this span belongs to.
    #' @return Character.
    trace_id = function() private$ctx$trace_id,

    #' @description This span's own id.
    #' @return Character.
    span_id = function() private$ctx$span_id,

    #' @description The parent's span id.
    #' @return Character; NA_character_ for a root.
    parent_id = function() private$parent,

    #' @description Operation name.
    #' @return Character.
    name = function() private$span_name,

    #' @description Current status.
    #' @return "UNSET", "OK" or "ERROR".
    status = function() private$span_status,

    #' @description Attach key=value (replacing an earlier value).
    #' @param key,value Strings.
    #' @return The span, invisibly. Errors (span_ended_error) once ended.
    set_attribute = function(key, value) {
      private$check_open()
      private$attributes[[key]] <- value
      invisible(self)
    },

    #' @description Set "UNSET", "OK" or "ERROR".
    #' @param status One of SPAN_STATUSES.
    #' @return The span, invisibly. Errors once ended (span_ended_error) or
    #'   for any other status (unknown_status_error).
    set_status = function(status) {
      private$check_open()
      if (!(is.character(status) && length(status) == 1 && status %in% SPAN_STATUSES)) {
        stop(errorCondition(sprintf("unknown span status %s", format(status)),
                            class = "unknown_status_error"))
      }
      private$span_status <- status
      invisible(self)
    },

    #' @description Finish the span and export it, unless the trace is not
    #'   sampled. An unsampled span still propagates its context, so
    #'   downstream services make the same decision; it is just never stored.
    #' @return The `span_data`, invisibly. Errors (span_ended_error) on a second call.
    end = function() {
      private$check_open()
      private$ended <- TRUE
      data <- span_data(private$ctx$trace_id, private$ctx$span_id, private$parent,
                        private$span_name, private$service, private$start_ms, private$clock(),
                        private$span_status, private$attributes)
      if (private$ctx$sampled) private$collector$export(data)
      invisible(data)
    }
  ),
  private = list(
    ctx = NULL, parent = NA_character_, span_name = NULL, service = NULL, clock = NULL,
    collector = NULL, start_ms = NULL, ended = FALSE, span_status = "UNSET", attributes = list(),
    check_open = function() {
      if (private$ended) {
        stop(errorCondition(sprintf("span '%s' already ended", private$span_name),
                            class = "span_ended_error"))
      }
    }
  )
)

#' Starts spans for one service.
Tracer <- R6::R6Class(
  "Tracer",
  public = list(
    #' @field service Name of the service.
    service = NULL,

    #' @description Create a tracer.
    #' @param service Service name.
    #' @param clock function() returning milliseconds.
    #' @param ids Object with next_trace_id() and next_span_id().
    #' @param collector SpanCollector receiving finished spans.
    initialize = function(service, clock, ids, collector) {
      self$service <- service
      private$clock <- clock
      private$ids <- ids
      private$collector <- collector
    },

    #' @description Start a child of `parent`, or the root of a new trace.
    #'   For a new trace the trace id is drawn before the span id.
    #' @param name Operation name.
    #' @param parent span_context or NULL.
    #' @return A Span.
    start_span = function(name, parent = NULL) {
      if (is.null(parent)) {
        trace_id <- private$ids$next_trace_id()
        parent_id <- NA_character_
        sampled <- TRUE
      } else {
        trace_id <- parent$trace_id
        parent_id <- parent$span_id
        sampled <- parent$sampled
      }
      ctx <- span_context(trace_id, private$ids$next_span_id(), sampled)
      Span$new(ctx, parent_id, name, self$service, private$clock, private$collector)
    },

    #' @description Continue the trace in `headers`; a missing or invalid
    #'   header starts a new trace. Never fails: a broken caller must not
    #'   break this service.
    #' @param name Operation name.
    #' @param headers Named list of headers.
    #' @return A Span.
    start_span_from_headers = function(name, headers) self$start_span(name, extract(headers))
  ),
  private = list(clock = NULL, ids = NULL, collector = NULL)
)

#' Format a context as a version-00 traceparent.
#'
#' @param context span_context.
#' @return "00-<trace id>-<span id>-<flags>", flags "01" when sampled, else "00".
format_traceparent <- function(context) {
  paste0("00-", context$trace_id, "-", context$span_id, "-", if (context$sampled) "01" else "00")
}

#' Parse a version-00 traceparent header.
#'
#' Strict on purpose: upper-case hex, all-zero ids and other versions are
#' rejected, so a garbled header starts a fresh trace instead of gluing
#' unrelated requests together.
#'
#' @param text Header value.
#' @return span_context, or NULL when invalid in any way.
parse_traceparent <- function(text) {
  if (!is.character(text) || length(text) != 1 || is.na(text)) return(NULL)
  # \z, not $: in PCRE `$` also matches before a final newline.
  if (!grepl("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}\\z", text, perl = TRUE)) return(NULL)
  trace_id <- substr(text, 4, 35)
  span_id <- substr(text, 37, 52)
  if (trace_id == strrep("0", 32) || span_id == strrep("0", 16)) return(NULL)
  flags <- strtoi(substr(text, 54, 55), base = 16L)
  span_context(trace_id, span_id, bitwAnd(flags, 1L) == 1L)
}

#' Write `traceparent` into headers.
#'
#' @param context span_context to propagate.
#' @param headers Named list of headers (may be empty).
#' @return The headers with `traceparent` set and any differently-cased copy
#'   removed (R lists are copied, so use the return value).
inject <- function(context, headers = list()) {
  if (length(headers)) headers <- headers[tolower(names(headers)) != TRACEPARENT_HEADER]
  headers[[TRACEPARENT_HEADER]] <- format_traceparent(context)
  headers
}

#' Read `traceparent` (header names are case-insensitive).
#'
#' @param headers Named list of headers.
#' @return span_context, or NULL when missing or invalid.
extract <- function(headers) {
  if (length(headers) == 0) return(NULL)
  hit <- which(tolower(names(headers)) == TRACEPARENT_HEADER)
  if (length(hit) == 0) return(NULL)
  parse_traceparent(headers[[hit[[1]]]])
}

#' Order spans by start time, then span id, so every language agrees.
#'
#' @param spans List of span_data.
#' @return The same spans, sorted.
.trace_order <- function(spans) {
  if (length(spans) < 2) return(spans)
  starts <- vapply(spans, function(s) as.numeric(s$start_ms), numeric(1))
  ids <- vapply(spans, function(s) s$span_id, character(1))
  spans[order(starts, ids, method = "radix")] # radix: byte order, not the locale's
}

#' A trace rebuilt from its spans. Build it with build_trace().
#'
#' A node is a list(span = span_data, children = list of nodes,
#' duration_ms = number).
TraceTree <- R6::R6Class(
  "TraceTree",
  public = list(
    #' @description Internal: use build_trace().
    #' @param roots List of nodes.
    initialize = function(roots) private$root_nodes <- roots,

    #' @description Top-level nodes: the real root plus any orphans, in start order.
    #' @return List of nodes.
    roots = function() private$root_nodes,

    #' @description A text waterfall, pre-order: "service:name 12ms", two
    #'   spaces per level, plus " ERROR" for a failed span.
    #' @return Character vector.
    render = function() {
      walk <- function(node, depth) {
        line <- sprintf("%s%s:%s %sms%s", strrep("  ", depth), node$span$service, node$span$name,
                        format(node$duration_ms, scientific = FALSE),
                        if (node$span$status == "ERROR") " ERROR" else "")
        c(line, unlist(lapply(node$children, walk, depth = depth + 1)))
      }
      unlist(lapply(private$root_nodes, walk, depth = 0))
    },

    #' @description From the first root, follow the child that finished last
    #'   until a leaf. Of children that ran at the same time, that is the one
    #'   the parent waited for. Children that ran one after another all took
    #'   their share, and this simple path names only the last. Ties keep the
    #'   earlier child.
    #' @return List of nodes.
    critical_path = function() {
      node <- private$root_nodes[[1]]
      path <- list(node)
      while (length(node$children)) {
        best <- node$children[[1]]
        for (child in node$children[-1]) {
          if (child$span$end_ms > best$span$end_ms) best <- child
        }
        path[[length(path) + 1]] <- best
        node <- best
      }
      path
    }
  ),
  private = list(root_nodes = list())
)

#' Rebuild the tree of one trace.
#'
#' A span whose parent is missing from `spans` becomes an extra root (its
#' parent's service may simply not have reported yet).
#'
#' @param spans List of span_data.
#' @return TraceTree. Errors (trace_error) for no spans, spans from several
#'   traces, a duplicated span id, or a cycle.
build_trace <- function(spans) {
  fail <- function(msg) stop(errorCondition(msg, class = "trace_error"))
  if (length(spans) == 0) fail("no spans")
  if (length(unique(vapply(spans, function(s) s$trace_id, character(1)))) != 1) {
    fail("spans belong to more than one trace")
  }
  ids <- vapply(spans, function(s) s$span_id, character(1))
  if (anyDuplicated(ids)) fail("duplicate span id")
  parents <- vapply(spans, function(s) s$parent_id, character(1))
  is_root <- is.na(parents) | !(parents %in% ids)
  reached <- 0
  node <- function(span) {
    reached <<- reached + 1
    kids <- spans[!is_root & parents == span$span_id]
    list(span = span, children = lapply(.trace_order(kids), node),
         duration_ms = span_duration_ms(span))
  }
  roots <- lapply(.trace_order(spans[is_root]), node)
  # Every span has a parent inside the set, yet some were never reached:
  # they point at each other in a loop.
  if (reached != length(spans)) fail("cycle in parent ids")
  TraceTree$new(roots)
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Distributed Tracing lesson: runs only when this file is executed.
#'
#' Traces one request across three services on a fake clock: spans share a
#' trace id, the W3C traceparent header carries the context between services,
#' and the collected spans are rebuilt into a tree with its critical path.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/distributedtracing/distributedtracing.R
#'
#' load_all.R, run_tests.R, source() and sys.source() all evaluate this file
#' inside a function call, so sys.nframe() is above 0 there and the block is
#' skipped; only `Rscript <file>` runs it at the top level (frame 0). The demo
#' lives in local(), so it adds no top-level names.
if (sys.nframe() == 0L) local({
  # Walk up from this script's own path to the folder holding load_all.R,
  # then load every lesson into this local scope (some lessons reuse helpers
  # from others, e.g. http_response() from apigateway.R).
  script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
  dir <- if (length(script)) dirname(normalizePath(sub("^--file=", "", script[[1]]))) else getwd()
  while (!file.exists(file.path(dir, "load_all.R"))) {
    if (dirname(dir) == dir) stop("load_all.R not found above this script")
    dir <- dirname(dir)
  }
  source(file.path(dir, "load_all.R"), local = environment())
  # Print one "step -> result" line; catch an error and print it instead.
  show <- function(step, value) {
    text <- vapply(as.list(value), function(v) paste(format(v, scientific = FALSE, trim = TRUE), collapse = " "), "")
    cat(step, " -> ", if (length(text)) paste(text, collapse = ", ") else "(none)", "\n", sep = "")
  }
  attempt <- function(expr) tryCatch(expr, error = function(e) paste("error:", conditionMessage(e)))

  cat("== Distributed Tracing ==\n")
  now <- 0
  clock <- function() now
  ids <- SequentialIdGenerator$new()
  collector <- SpanCollector$new()
  gateway <- Tracer$new("gateway", clock, ids, collector)
  orders <- Tracer$new("orders", clock, ids, collector)
  payments <- Tracer$new("payments", clock, ids, collector)
  root <- gateway$start_span("GET /checkout")
  # Crossing a service boundary: the context travels in the traceparent header.
  headers <- inject(root$context(), list(accept = "json"))
  show("traceparent sent to orders", headers[["traceparent"]])
  now <- 5
  order_span <- orders$start_span_from_headers("load order", headers)
  now <- 25
  order_span$set_attribute("order.id", "o-7")$set_status("OK")$end()
  now <- 30
  pay_span <- payments$start_span_from_headers("charge card", inject(root$context()))
  now <- 110
  pay_span$set_status("ERROR")$end()
  now <- 120
  root$end()
  show("spans collected / traces", c(length(collector$spans()), length(collector$trace_ids())))
  show("child's parent_id == root span_id", identical(order_span$parent_id(), root$span_id()))
  tree <- build_trace(collector$trace(root$trace_id()))
  cat("build_trace(...)$render() ->\n"); cat(paste0("  ", tree$render()), sep = "\n")
  # The critical path follows the child that finished last at each level.
  show("critical_path()", vapply(tree$critical_path(), function(n) n$span$name, ""))
  # Edge case: an unsampled parent propagates "do not record" to its children.
  unsampled <- parse_traceparent(sprintf("00-%s-%s-00", strrep("a", 32), strrep("b", 16)))
  before <- length(collector$spans())
  orders$start_span("background job", parent = unsampled)$end()
  show("child of an unsampled parent exported?", length(collector$spans()) > before)
  show("is.null(parse_traceparent('00-xyz')) (malformed header)", is.null(parse_traceparent("00-xyz")))
  show("end() a span twice", attempt(root$end()))
  show("set_status('FINE')", attempt(gateway$start_span("x")$set_status("FINE")))
  show("build_trace(list())", attempt(build_trace(list())))
})
