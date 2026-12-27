# Correlation ID: one id ties together everything a single request caused,
# in every service.
#
# A CorrelationMiddleware wraps each service's handler. For every incoming
# request it
#   1. reads X-Correlation-ID (header names are case-insensitive) and keeps it
#      if it is valid, or makes a new one with the injected generator;
#   2. stores it in a RequestContext handed to the handler;
#   3. adds it to every log line the handler writes through that context;
#   4. adds it to every downstream request made through that context; and
#   5. echoes it in the response.
#
# An incoming id that is empty, longer than 64 characters or contains other
# characters than [A-Za-z0-9._-] is replaced (and a WARN line says so):
# copying attacker-controlled text into headers and logs invites header and
# log injection.
#
# Log lines use the layout of the logaggregation lesson, so an Aggregator can
# parse them. Behaviour matches fixtures/regression/correlationid.json.
#
# R notes: requests and responses are plain lists (as in the apigateway
# lesson): request = list(method, path, headers, body), response =
# list(status, headers, body), headers a named list. This file does not use
# the logaggregation code, so it carries its own small line formatter.
#
# Author: Animesh Kumar Dubey

#' The header that carries the id between services.
CORRELATION_HEADER <- "X-Correlation-ID"

#' Is this a correlation id we may copy into headers and logs?
#'
#' @param value Candidate id.
#' @return TRUE for 1 to 64 characters, each a letter, digit, ".", "_" or "-".
is_valid_correlation_id <- function(value) {
  # \z, not $: in PCRE `$` also matches before a final newline.
  is.character(value) && length(value) == 1 && !is.na(value) &&
    grepl("^[A-Za-z0-9._-]{1,64}\\z", value, perl = TRUE)
}

#' Deterministic id generator (use random UUIDs in production).
#'
#' @param prefix Text before the counter.
#' @return function() returning prefix1, prefix2, ...
sequential_ids <- function(prefix) {
  counter <- 0L
  function() {
    counter <<- counter + 1L
    paste0(prefix, counter)
  }
}

#' A request for an in-process service.
#'
#' @param method HTTP method.
#' @param path Path, e.g. "/orders".
#' @param headers Named list of headers.
#' @param body Body.
#' @return list(method, path, headers, body).
service_request <- function(method, path, headers = list(), body = "") {
  list(method = method, path = path, headers = as.list(headers), body = body)
}

#' A response from an in-process service.
#'
#' @param status HTTP status code.
#' @param body Body.
#' @param headers Named list of headers.
#' @return list(status, headers, body).
service_response <- function(status, body = "", headers = list()) {
  list(status = as.integer(status), headers = as.list(headers), body = body)
}

#' Case-insensitive header lookup.
#'
#' @param headers Named list of headers.
#' @param name Header name.
#' @return The value, or NULL when absent.
header_value <- function(headers, name) {
  if (length(headers) == 0) return(NULL)
  hit <- which(tolower(names(headers)) == tolower(name))
  if (length(hit) == 0) NULL else headers[[hit[[1]]]]
}

#' Set a header, dropping differently-cased copies so the receiver sees
#' exactly one value.
#'
#' @param headers Named list of headers (or NULL).
#' @param name Header name.
#' @param value Header value.
#' @return The updated headers.
with_header <- function(headers, name, value) {
  headers <- as.list(headers)
  if (length(headers)) headers <- headers[tolower(names(headers)) != tolower(name)]
  headers[[name]] <- value
  headers
}

#' The code points of a string; a byte that is not valid UTF-8 becomes "<ff>".
#' @param text String.
#' @return Integer vector.
.cid_codes <- function(text) utf8ToInt(iconv(text, "UTF-8", "UTF-8", sub = "byte"))

#' Characters that end a line, or steer a terminal (ESC), for some reader of
#' the log. U+2028 and U+2029 separate lines and paragraphs.
#' @param cps Code points.
#' @return Logical vector.
.cid_control <- function(cps) cps < 32L | (cps >= 127L & cps <= 159L) | cps %in% c(0x2028L, 0x2029L)

#' Quote a string as JSON (the logaggregation layout).
#' @param text String.
#' @return Quoted string.
.cid_json_string <- function(text) {
  pieces <- vapply(.cid_codes(text), function(ch) {
    switch(as.character(ch),
           `34` = "\\\"", `92` = "\\\\", `10` = "\\n", `13` = "\\r", `9` = "\\t",
           if (.cid_control(ch)) sprintf("\\u%04x", ch) else intToUtf8(ch))
  }, character(1))
  paste0("\"", paste(pieces, collapse = ""), "\"")
}

#' A key=value value, quoted only when a bare value would be misread.
#' @param text String.
#' @return The value as written.
.cid_kv_value <- function(text) {
  cps <- .cid_codes(text)
  if (length(cps) > 0 && !any(cps %in% c(32L, 34L, 61L, 92L)) && !any(.cid_control(cps))) return(text)
  pieces <- vapply(cps, function(ch) {
    switch(as.character(ch),
           `34` = "\\\"", `92` = "\\\\", `10` = "\\n", `13` = "\\r", `9` = "\t",
           if (.cid_control(ch)) sprintf("\\u%04x", ch) else intToUtf8(ch))
  }, character(1))
  paste0("\"", paste(pieces, collapse = ""), "\"")
}

#' One log line: ts, level, msg, then the fields sorted by key (the layout of
#' the logaggregation lesson).
#'
#' @param format "kv" or "json".
#' @param ts Milliseconds.
#' @param level Upper-case level.
#' @param message Message.
#' @param fields Named list of strings.
#' @return Character string.
format_correlated_line <- function(format, ts, level, message, fields = list()) {
  fields <- lapply(as.list(fields), as.character)
  if (length(fields)) fields <- fields[order(names(fields), method = "radix")] # byte order
  keys <- names(fields)
  if (format == "json") {
    parts <- c(sprintf("\"ts\":%.0f", as.numeric(ts)), paste0("\"level\":", .cid_json_string(level)),
               paste0("\"msg\":", .cid_json_string(message)),
               vapply(keys, function(k) paste0(.cid_json_string(k), ":", .cid_json_string(fields[[k]])),
                      character(1)))
    return(paste0("{", paste(parts, collapse = ","), "}"))
  }
  parts <- c(sprintf("ts=%.0f", as.numeric(ts)), paste0("level=", level), paste0("msg=", .cid_kv_value(message)),
             vapply(keys, function(k) paste0(k, "=", .cid_kv_value(fields[[k]])), character(1)))
  paste(parts, collapse = " ")
}

#' Per-request state: the correlation id plus helpers that carry it along.
#' Created by CorrelationMiddleware for each request.
RequestContext <- R6::R6Class(
  "RequestContext",
  public = list(
    #' @field correlation_id The id of this request.
    correlation_id = NULL,
    #' @field service The service handling the request.
    service = NULL,

    #' @description Internal: created by CorrelationMiddleware.
    #' @param correlation_id The id.
    #' @param service Service name.
    #' @param clock function() returning milliseconds.
    #' @param sink function(service, line).
    #' @param log_format "kv" or "json".
    initialize = function(correlation_id, service, clock, sink, log_format) {
      self$correlation_id <- correlation_id
      self$service <- service
      private$clock <- clock
      private$sink <- sink
      private$log_format <- log_format
      lockBinding("correlation_id", self) # the id must not change mid-request
    },

    #' @description Write one line that always includes `correlation_id`. A
    #'   `correlation_id` in `fields` is overwritten: the context is the single
    #'   source of truth, so a stale id cannot leak into the logs.
    #' @param level DEBUG, INFO, WARN or ERROR (any case).
    #' @param message Message.
    #' @param fields Named list of strings.
    #' @return The line, invisibly. Errors (unknown_level_error) for another level.
    log = function(level, message, fields = list()) {
      upper <- if (is.character(level) && length(level) == 1 && !is.na(level)) toupper(level) else ""
      if (!upper %in% c("DEBUG", "INFO", "WARN", "ERROR")) {
        stop(errorCondition(sprintf("unknown log level %s", format(level)), class = "unknown_level_error"))
      }
      fields <- as.list(fields)
      fields[["correlation_id"]] <- self$correlation_id
      line <- format_correlated_line(private$log_format, private$clock(), upper, message, fields)
      private$sink(self$service, line)
      invisible(line)
    },

    #' @description A copy of `request` that carries this context's id.
    #' @param request A service_request() list.
    #' @return The request with X-Correlation-ID set.
    outgoing = function(request) {
      request$headers <- with_header(request$headers, CORRELATION_HEADER, self$correlation_id)
      request
    },

    #' @description Call another (wrapped) service with the id attached.
    #' @param downstream function(request) returning a response.
    #' @param request A service_request() list.
    #' @return The downstream response.
    call = function(downstream, request) downstream(self$outgoing(request))
  ),
  private = list(clock = NULL, sink = NULL, log_format = NULL)
)

#' Wraps handlers so every request has a correlation id end to end.
CorrelationMiddleware <- R6::R6Class(
  "CorrelationMiddleware",
  public = list(
    #' @field service Name of the service.
    service = NULL,

    #' @description Create the middleware for one service.
    #' @param service Service name.
    #' @param id_generator function() making a new id when none (or a bad one) arrives.
    #' @param clock function() returning milliseconds for each line's ts.
    #' @param sink function(service, line).
    #' @param log_format "kv" (default) or "json".
    initialize = function(service, id_generator, clock, sink, log_format = "kv") {
      if (!(is.character(log_format) && length(log_format) == 1 && log_format %in% c("kv", "json"))) {
        stop(errorCondition(sprintf("unknown log format %s", format(log_format)),
                            class = "unknown_format_error"))
      }
      self$service <- service
      private$id_generator <- id_generator
      private$clock <- clock
      private$sink <- sink
      private$log_format <- log_format
    },

    #' @description The incoming id if it is valid, else a new one.
    #' @param request A service_request() list.
    #' @return list(id = ..., replaced = TRUE when a header was present but invalid).
    resolve_id = function(request) {
      incoming <- header_value(request$headers, CORRELATION_HEADER)
      if (is_valid_correlation_id(incoming)) return(list(id = incoming, replaced = FALSE))
      list(id = private$id_generator(), replaced = !is.null(incoming))
    },

    #' @description Turn `handler(request, context)` into `function(request)`.
    #' @param handler function(request, context) returning a response list.
    #' @return function(request) returning a response list that always
    #'   carries X-Correlation-ID.
    wrap = function(handler) {
      force(handler)
      function(request) {
        resolved <- self$resolve_id(request)
        context <- RequestContext$new(resolved$id, self$service, private$clock, private$sink,
                                      private$log_format)
        # The bad value itself is not logged: it may contain CR/LF or forged fields.
        if (resolved$replaced) context$log("WARN", "invalid correlation id replaced")
        # The handler sees the id in its headers too, exactly once.
        response <- handler(context$outgoing(request), context)
        response$headers <- with_header(response$headers, CORRELATION_HEADER, resolved$id)
        response
      }
    }
  ),
  private = list(id_generator = NULL, clock = NULL, sink = NULL, log_format = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Correlation ID lesson: runs only when this file is executed.
#'
#' Wraps two services in CorrelationMiddleware: an incoming X-Correlation-ID is
#' kept (or a fresh one minted, or an invalid one replaced), stamped on every
#' log line, forwarded to downstream calls and echoed on the response.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/correlationid/correlationid.R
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

  cat("== Correlation ID ==\n")
  now <- 0
  lines <- character()
  sink <- function(service, line) lines <<- c(lines, sprintf("[%s] %s", service, line))
  ids <- sequential_ids("cid-")
  payments <- CorrelationMiddleware$new("payments", ids, function() now, sink)$wrap(function(req, ctx) {
    ctx$log("INFO", "charging", list(amount = 1250))
    service_response(200L, "charged")
  })
  orders <- CorrelationMiddleware$new("orders", ids, function() now, sink, log_format = "json")$wrap(function(req, ctx) {
    ctx$log("INFO", "order received")
    # The downstream call carries the same id without the handler passing it by hand.
    paid <- ctx$call(payments, service_request("POST", "/charge"))
    service_response(201L, paste("order ok,", paid$body))
  })
  r <- orders(service_request("POST", "/orders", list(`X-Correlation-ID` = "checkout-42")))
  show("incoming id 'checkout-42': response status / header", c(r$status, header_value(r$headers, CORRELATION_HEADER)))
  cat("log lines ->\n"); cat(paste0("  ", lines), sep = "\n")
  # No id: the edge service mints one and every hop reuses it.
  lines <- character()
  r <- orders(service_request("POST", "/orders"))
  show("no incoming id: response header", header_value(r$headers, CORRELATION_HEADER))
  # An unsafe id (spaces, newline) is never echoed into logs: it is replaced.
  lines <- character()
  r <- orders(service_request("POST", "/orders", list(`x-correlation-id` = "bad id\nlevel=ERROR")))
  show("invalid incoming id: response header", header_value(r$headers, CORRELATION_HEADER))
  show("first log line", lines[1])
  show("is_valid_correlation_id(strrep('a', 65))", is_valid_correlation_id(strrep("a", 65)))
  ctx <- RequestContext$new("cid-x", "svc", function() 0, function(s, l) NULL, "kv")
  show("ctx$correlation_id <- 'other' (locked)", attempt(ctx$correlation_id <- "other"))
  show("ctx$log('LOUD', 'x')", attempt(ctx$log("LOUD", "x")))
})
