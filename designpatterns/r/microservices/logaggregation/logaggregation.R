# Log aggregation: one searchable place for the logs of every service.
#
# Each service writes structured lines in its own format. This lesson has two:
#
#   JSON lines:    {"ts":1000,"level":"INFO","msg":"order created","order_id":"42"}
#   key=value:     ts=1000 level=INFO msg="order created" order_id=42
#
# The Aggregator receives every line together with the name of the service
# that wrote it (a log shipper knows which container it tails), parses both
# formats into one `log_record` shape, drops and counts lines it cannot parse,
# and answers queries by service, minimum level, time range and field values.
# Results are sorted by timestamp, then by arrival order, so a line that
# arrives late still shows up in the right place.
#
# Behaviour matches fixtures/regression/logaggregation.json; the exact grammar
# is in designpatterns/contracts/microservices_observability.md.
#
# R notes: the JSON reader below is hand-written (base R has none), and only
# accepts the flat objects this lesson needs. Timestamps are doubles, which
# hold every whole number up to 2^53 exactly (about 285,000 years of ms).
# Errors are conditions of class `unknown_level_error`,
# `invalid_query_error` or `unknown_format_error`.
#
# Author: Animesh Kumar Dubey

#' The four levels, least severe first.
LOG_LEVELS <- c("DEBUG", "INFO", "WARN", "ERROR")

#' Case-insensitive level lookup.
#'
#' @param text Level name, e.g. "warn".
#' @return The upper-case name. Errors (unknown_level_error) for anything else.
parse_log_level <- function(text) {
  level <- if (is.character(text) && length(text) == 1 && !is.na(text)) toupper(text) else ""
  if (!level %in% LOG_LEVELS) {
    stop(errorCondition(sprintf("unknown log level %s", format(text)), class = "unknown_level_error"))
  }
  level
}

#' The one shape every line is parsed into.
#'
#' @param timestamp_ms When the line was written (milliseconds).
#' @param service The service the shipper says it came from.
#' @param level One of LOG_LEVELS.
#' @param message The `msg` value.
#' @param fields Named list of strings: every key except ts, level and msg.
#' @return A list of class `log_record`.
log_record <- function(timestamp_ms, service, level, message, fields = list()) {
  structure(list(timestamp_ms = timestamp_ms, service = service, level = level,
                 message = message, fields = fields),
            class = "log_record")
}

.LOGAGG_RESERVED <- c("ts", "level", "msg")
.LOGAGG_MAX_INT_DIGITS <- 18 # fits a signed 64-bit integer in every language of the repo

#' Turn parsed key/values into a record, or NULL if a reserved key is wrong.
#'
#' @param service Service name.
#' @param values Named list of strings (insertion order).
#' @return log_record or NULL.
.logagg_to_record <- function(service, values) {
  if (!all(.LOGAGG_RESERVED %in% names(values))) return(NULL)
  if (!grepl("^[0-9]{1,18}\\z", values$ts, perl = TRUE)) return(NULL)
  level <- toupper(values$level)
  if (!level %in% LOG_LEVELS) return(NULL)
  fields <- values[!names(values) %in% .LOGAGG_RESERVED]
  if (length(fields) == 0) fields <- list() # no stray empty names attribute
  log_record(as.numeric(values$ts), service, level, values$msg, fields)
}

#' Store `value` under `key`, keeping the first position of a repeated key
#' (its last value wins).
#'
#' @param values Named list.
#' @param key,value Strings.
#' @return The updated list.
.logagg_put <- function(values, key, value) {
  values[key] <- list(value)
  values
}

#' Read one flat JSON object.
#'
#' @param cps Integer code points of the line.
#' @return list(values = named list of strings, kinds = named character of
#'   "str" / "int" / "bool"), or NULL on any syntax or type error.
.logagg_read_json <- function(cps) {
  n <- length(cps)
  i <- 1L
  peek <- function() if (i <= n) cps[[i]] else -1L
  skip_ws <- function() while (i <= n && cps[[i]] %in% c(32L, 9L, 10L, 13L)) i <<- i + 1L
  hex4 <- function() {
    if (i + 3L > n) return(NA_integer_)
    txt <- intToUtf8(cps[i:(i + 3L)])
    if (!grepl("^[0-9A-Fa-f]{4}\\z", txt, perl = TRUE)) return(NA_integer_)
    i <<- i + 4L
    strtoi(txt, base = 16L)
  }
  # \" \\ \/ \b \f \n \r \t, keyed by the code point after the backslash.
  simple <- c(`34` = 34L, `92` = 92L, `47` = 47L, `98` = 8L, `102` = 12L,
              `110` = 10L, `114` = 13L, `116` = 9L)
  read_string <- function() { # i is on the opening quote
    i <<- i + 1L
    out <- integer()
    repeat {
      if (i > n) return(NULL)
      ch <- cps[[i]]
      if (ch == 34L) { i <<- i + 1L; return(intToUtf8(out)) }
      if (ch < 32L) return(NULL) # raw control characters are not allowed
      if (ch != 92L) { out <- c(out, ch); i <<- i + 1L; next }
      if (i + 1L > n) return(NULL)
      e <- cps[[i + 1L]]
      i <<- i + 2L
      if (as.character(e) %in% names(simple)) { out <- c(out, simple[[as.character(e)]]); next }
      if (e != 117L) return(NULL) # \u
      u <- hex4()
      if (is.na(u)) return(NULL)
      if (u >= 0xD800 && u <= 0xDBFF && i + 1L <= n && cps[[i]] == 92L && cps[[i + 1L]] == 117L) {
        save <- i
        i <<- i + 2L
        low <- hex4()
        if (is.na(low)) return(NULL)
        if (low >= 0xDC00 && low <= 0xDFFF) {
          out <- c(out, 0x10000L + (u - 0xD800L) * 1024L + (low - 0xDC00L))
          next
        }
        i <<- save # not a low surrogate: read it again on its own
      }
      # A lone surrogate cannot live in a UTF-8 string, so it is dropped.
      if (u < 0xD800 || u > 0xDFFF) out <- c(out, u)
    }
  }
  read_integer <- function() {
    start <- i
    if (peek() == 45L) i <<- i + 1L # '-'
    digits_from <- i
    while (i <= n && cps[[i]] >= 48L && cps[[i]] <= 57L) i <<- i + 1L
    nd <- i - digits_from
    if (nd == 0) return(NULL)
    if (nd > 1 && cps[[digits_from]] == 48L) return(NULL) # leading zero
    if (peek() %in% c(46L, 101L, 69L)) return(NULL) # '.', 'e', 'E': not an integer
    if (nd > .LOGAGG_MAX_INT_DIGITS) return(NULL)
    intToUtf8(cps[start:(i - 1L)])
  }
  literal <- function(word) {
    w <- utf8ToInt(word)
    end <- i + length(w) - 1L
    if (end > n || !identical(cps[i:end], w)) return(FALSE)
    i <<- end + 1L
    TRUE
  }

  values <- list()
  kinds <- character()
  skip_ws()
  if (peek() != 123L) return(NULL) # '{'
  i <- i + 1L
  skip_ws()
  if (peek() == 125L) { # '}'
    i <- i + 1L
  } else {
    repeat {
      skip_ws()
      if (peek() != 34L) return(NULL)
      key <- read_string()
      if (is.null(key)) return(NULL)
      skip_ws()
      if (peek() != 58L) return(NULL) # ':'
      i <- i + 1L
      skip_ws()
      ch <- peek()
      if (ch == 34L) {
        value <- read_string()
        kind <- "str"
      } else if (ch == 45L || (ch >= 48L && ch <= 57L)) {
        value <- read_integer()
        kind <- "int"
      } else if (ch == 116L && literal("true")) {
        value <- "true"
        kind <- "bool"
      } else if (ch == 102L && literal("false")) {
        value <- "false"
        kind <- "bool"
      } else {
        return(NULL) # null, object, array or garbage
      }
      if (is.null(value)) return(NULL)
      values <- .logagg_put(values, key, value)
      kinds[key] <- kind
      skip_ws()
      ch <- peek()
      i <- i + 1L
      if (ch == 125L) break
      if (ch != 44L) return(NULL) # ','
    }
  }
  skip_ws()
  if (i <= n) return(NULL) # anything after the object
  list(values = values, kinds = kinds)
}

#' Parse one JSON object line.
#'
#' @param service Service name.
#' @param line The line.
#' @return log_record, or NULL if it breaks any rule of the contract.
parse_json_line <- function(service, line) {
  cps <- utf8ToInt(line)
  if (anyNA(cps)) return(NULL) # not valid UTF-8
  obj <- .logagg_read_json(cps)
  if (is.null(obj)) return(NULL)
  # "ts":"1000" is a string, not a timestamp; "msg":42 is not a message.
  want <- c(ts = "int", level = "str", msg = "str")
  for (key in intersect(names(want), names(obj$kinds))) {
    if (obj$kinds[[key]] != want[[key]]) return(NULL)
  }
  .logagg_to_record(service, obj$values)
}

#' Parse `key=value` tokens separated by spaces.
#'
#' @param service Service name.
#' @param line The line.
#' @return log_record, or NULL on any syntax error.
parse_key_value_line <- function(service, line) {
  cps <- utf8ToInt(line)
  if (anyNA(cps)) return(NULL)
  n <- length(cps)
  values <- list()
  i <- 1L
  while (i <= n) {
    if (cps[[i]] == 32L) { i <- i + 1L; next }
    rest <- if (i <= n) i:n else integer()
    eq <- rest[cps[rest] == 61L][1]
    space <- rest[cps[rest] == 32L][1]
    if (is.na(eq) || (!is.na(space) && space < eq)) return(NULL) # a token without '='
    key <- if (eq > i) intToUtf8(cps[i:(eq - 1L)]) else ""
    if (!grepl("^[A-Za-z_][A-Za-z0-9_.]*\\z", key, perl = TRUE)) return(NULL)
    i <- eq + 1L
    if (i <= n && cps[[i]] == 34L) {
      out <- integer()
      i <- i + 1L
      repeat {
        if (i > n) return(NULL) # missing closing quote
        ch <- cps[[i]]
        if (ch == 34L) { i <- i + 1L; break }
        if (ch == 92L) {
          if (i + 5L <= n && cps[[i + 1L]] == 117L) { # \uXXXX
            hex <- intToUtf8(cps[(i + 2L):(i + 5L)])
            if (!grepl("^[0-9A-Fa-f]{4}\\z", hex, perl = TRUE)) return(NULL)
            code <- strtoi(hex, base = 16L)
            if (code >= 0xD800 && code <= 0xDFFF) return(NULL) # half of a surrogate pair
            out <- c(out, code)
            i <- i + 6L
            next
          }
          if (i + 1L > n || !cps[[i + 1L]] %in% c(34L, 92L, 110L, 114L)) return(NULL)
          out <- c(out, switch(as.character(cps[[i + 1L]]), `110` = 10L, `114` = 13L, cps[[i + 1L]]))
          i <- i + 2L
          next
        }
        out <- c(out, ch)
        i <- i + 1L
      }
      if (i <= n && cps[[i]] != 32L) return(NULL) # msg="a"b is ambiguous, refuse it
      values <- .logagg_put(values, key, intToUtf8(out))
    } else {
      end <- i
      while (end <= n && cps[[end]] != 32L) end <- end + 1L
      value <- if (end > i) cps[i:(end - 1L)] else integer()
      if (34L %in% value) return(NULL)
      values <- .logagg_put(values, key, intToUtf8(value))
      i <- end
    }
  }
  .logagg_to_record(service, values)
}

#' Detect the format (`{` means JSON) and parse.
#'
#' @param service Service name.
#' @param line The raw line.
#' @return log_record, or NULL for an unparseable line.
parse_log_line <- function(service, line) {
  if (!is.character(line) || length(line) != 1 || is.na(line)) return(NULL)
  line <- sub("[ \t\r\n]+\\z", "", sub("^[ \t\r\n]+", "", line, perl = TRUE), perl = TRUE)
  if (!nzchar(line)) return(NULL)
  if (startsWith(line, "{")) parse_json_line(service, line) else parse_key_value_line(service, line)
}

#' The code points of a string; a byte that is not valid UTF-8 becomes "<ff>".
#' @param text String.
#' @return Integer vector.
.logagg_codes <- function(text) utf8ToInt(iconv(text, "UTF-8", "UTF-8", sub = "byte"))

#' Characters that end a line, or steer a terminal (ESC), for some reader of
#' the log. U+2028 and U+2029 separate lines and paragraphs.
#' @param cps Code points.
#' @return Logical vector.
.logagg_control <- function(cps) cps < 32L | (cps >= 127L & cps <= 159L) | cps %in% c(0x2028L, 0x2029L)

#' Quote a string as JSON.
#'
#' @param text String.
#' @return The quoted, escaped string.
.logagg_json_string <- function(text) {
  cps <- .logagg_codes(text)
  pieces <- vapply(cps, function(ch) {
    switch(as.character(ch),
           `34` = "\\\"", `92` = "\\\\", `10` = "\\n", `13` = "\\r", `9` = "\\t",
           if (.logagg_control(ch)) sprintf("\\u%04x", ch) else intToUtf8(ch))
  }, character(1))
  paste0("\"", paste(pieces, collapse = ""), "\"")
}

#' A key=value value, quoted only when a bare value would be misread.
#'
#' @param text String.
#' @return The value as written.
.logagg_kv_value <- function(text) {
  cps <- .logagg_codes(text)
  if (length(cps) > 0 && !any(cps %in% c(32L, 34L, 61L, 92L)) && !any(.logagg_control(cps))) return(text)
  pieces <- vapply(cps, function(ch) {
    switch(as.character(ch),
           `34` = "\\\"", `92` = "\\\\", `10` = "\\n", `13` = "\\r", `9` = "\t",
           if (.logagg_control(ch)) sprintf("\\u%04x", ch) else intToUtf8(ch))
  }, character(1))
  paste0("\"", paste(pieces, collapse = ""), "\"")
}

#' Fields sorted by key in byte order (not the locale's).
#'
#' @param fields Named list (or named character vector) of strings.
#' @return Named list.
.logagg_sorted_fields <- function(fields) {
  fields <- lapply(as.list(fields), as.character)
  if (length(fields) == 0) return(list())
  fields[order(names(fields), method = "radix")]
}

#' One compact JSON object: ts, level, msg, then fields sorted by key.
#'
#' @param ts Timestamp in milliseconds (whole number).
#' @param level Level name (any case).
#' @param message Message.
#' @param fields Named list of strings.
#' @return Character string.
format_json_line <- function(ts, level, message, fields = list()) {
  fields <- .logagg_sorted_fields(fields)
  parts <- c(sprintf("\"ts\":%.0f", as.numeric(ts)),
             paste0("\"level\":", .logagg_json_string(parse_log_level(level))),
             paste0("\"msg\":", .logagg_json_string(message)),
             vapply(names(fields), function(k) {
               paste0(.logagg_json_string(k), ":", .logagg_json_string(fields[[k]]))
             }, character(1)))
  paste0("{", paste(parts, collapse = ","), "}")
}

#' `ts=.. level=.. msg=..` then fields sorted by key, quoting where needed.
#'
#' @inheritParams format_json_line
#' @return Character string.
format_key_value_line <- function(ts, level, message, fields = list()) {
  fields <- .logagg_sorted_fields(fields)
  parts <- c(sprintf("ts=%.0f", as.numeric(ts)),
             paste0("level=", parse_log_level(level)),
             paste0("msg=", .logagg_kv_value(message)),
             vapply(names(fields), function(k) paste0(k, "=", .logagg_kv_value(fields[[k]])),
                    character(1)))
  paste(parts, collapse = " ")
}

#' What a service uses to write structured lines in its chosen format.
ServiceLogger <- R6::R6Class(
  "ServiceLogger",
  public = list(
    #' @field service Name of the service.
    service = NULL,

    #' @description Create a logger.
    #' @param service Service name.
    #' @param format "json" or "kv".
    #' @param clock function() returning milliseconds.
    #' @param sink function(service, line), usually wrapping Aggregator$ingest.
    initialize = function(service, format, clock, sink) {
      if (!(is.character(format) && length(format) == 1 && format %in% c("json", "kv"))) {
        stop(errorCondition(sprintf("unknown log format %s", format(format)), class = "unknown_format_error"))
      }
      self$service <- service
      private$formatter <- if (format == "json") format_json_line else format_key_value_line
      private$clock <- clock
      private$sink <- sink
    },

    #' @description Format one line, hand it to the sink and return it.
    #' @param level Level name (any case).
    #' @param message Message.
    #' @param fields Named list of strings.
    #' @return The line, invisibly.
    log = function(level, message, fields = list()) {
      line <- private$formatter(private$clock(), level, message, fields)
      private$sink(self$service, line)
      invisible(line)
    }
  ),
  private = list(formatter = NULL, clock = NULL, sink = NULL)
)

#' A query: filters combined with AND; NULL means "do not filter on this".
#'
#' `from_ts` is inclusive and `to_ts` exclusive, so adjacent windows never
#' count a line twice.
#'
#' @param service Only this service.
#' @param min_level Only this level or more severe.
#' @param from_ts Only ts >= from_ts.
#' @param to_ts Only ts < to_ts.
#' @param fields Named list: only records whose fields have all these values.
#' @return A list of class `log_query`.
log_query <- function(service = NULL, min_level = NULL, from_ts = NULL, to_ts = NULL, fields = list()) {
  structure(list(service = service, min_level = min_level, from_ts = from_ts, to_ts = to_ts,
                 fields = as.list(fields)),
            class = "log_query")
}

#' Collects lines from many services and answers queries.
Aggregator <- R6::R6Class(
  "Aggregator",
  public = list(
    #' @description Parse and store one line. Never fails: one malformed line
    #'   must not stop the pipeline.
    #' @param service Service that wrote the line.
    #' @param line The line.
    #' @return TRUE if stored, FALSE (and counted) when unparseable.
    ingest = function(service, line) {
      record <- parse_log_line(service, line)
      if (is.null(record)) {
        private$dropped <- private$dropped + 1L
        return(FALSE)
      }
      private$items[[length(private$items) + 1]] <- record
      TRUE
    },

    #' @description Every stored record, in arrival order.
    #' @return List of log_record.
    records = function() private$items,

    #' @description How many lines could not be parsed.
    #' @return Integer.
    dropped_count = function() private$dropped,

    #' @description Matching records sorted by timestamp, then arrival order.
    #' @param q A log_query().
    #' @return List of log_record. Errors for an unknown min_level
    #'   (unknown_level_error) or from_ts > to_ts (invalid_query_error).
    query = function(q = log_query()) {
      min_rank <- if (is.null(q$min_level)) 0L else match(parse_log_level(q$min_level), LOG_LEVELS)
      if (!is.null(q$from_ts) && !is.null(q$to_ts) && q$from_ts > q$to_ts) {
        stop(errorCondition("from_ts must not be after to_ts", class = "invalid_query_error"))
      }
      keep <- vapply(private$items, function(r) {
        (is.null(q$service) || r$service == q$service) &&
          match(r$level, LOG_LEVELS) >= min_rank &&
          (is.null(q$from_ts) || r$timestamp_ms >= q$from_ts) &&
          (is.null(q$to_ts) || r$timestamp_ms < q$to_ts) &&
          all(vapply(names(q$fields), function(k) identical(r$fields[[k]], q$fields[[k]]), logical(1)))
      }, logical(1))
      hits <- private$items[keep]
      if (length(hits) < 2) return(hits)
      ts <- vapply(hits, function(r) r$timestamp_ms, numeric(1))
      hits[order(ts, method = "radix")] # radix sort is stable: equal ts keep arrival order
    },

    #' @description Matching records per level; every level is present, zero included.
    #' @param q A log_query().
    #' @return Named integer vector c(DEBUG = , INFO = , WARN = , ERROR = ).
    count_by_level = function(q = log_query()) {
      levels <- vapply(self$query(q), function(r) r$level, character(1))
      counts <- vapply(LOG_LEVELS, function(l) sum(levels == l), integer(1))
      counts
    }
  ),
  private = list(items = list(), dropped = 0L)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Log Aggregation lesson: runs only when this file is executed.
#'
#' Has two services log in different formats (JSON and key=value) into one
#' Aggregator, which parses both into one record shape, counts lines it cannot
#' parse, and answers queries by service, level, time and field.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/logaggregation/logaggregation.R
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

  cat("== Log Aggregation ==\n")
  now <- 1000
  agg <- Aggregator$new()
  sink <- function(service, line) agg$ingest(service, line)
  orders <- ServiceLogger$new("orders", "json", function() now, sink)
  payments <- ServiceLogger$new("payments", "kv", function() now, sink)
  show("orders$log('INFO', ...) wrote", orders$log("INFO", "order placed", list(order_id = "o-7")))
  now <- 1005
  show("payments$log('ERROR', ...) wrote", payments$log("ERROR", "card declined", list(order_id = "o-7", code = "51")))
  now <- 1010
  orders$log("warn", "slow query", list(ms = 950))
  # Lines from elsewhere: one valid, two broken ones the aggregator must drop.
  agg$ingest("legacy", "ts=999 level=DEBUG msg=\"cache warm\"")
  agg$ingest("legacy", "{\"ts\": 1001, \"level\": \"INFO\"")
  agg$ingest("legacy", "level=INFO msg=no-timestamp")
  show("records / dropped_count()", c(length(agg$records()), agg$dropped_count()))
  fmt <- function(rs) vapply(rs, function(r) sprintf("%.0f %s %s '%s'", r$timestamp_ms, r$service, r$level, r$message), "")
  show("query() all, sorted by ts", fmt(agg$query()))
  show("query(min_level = 'WARN')", fmt(agg$query(log_query(min_level = "WARN"))))
  # One request across services: filter on a shared field.
  show("query(fields = list(order_id = 'o-7'))", fmt(agg$query(log_query(fields = list(order_id = "o-7")))))
  show("query(service = 'orders', from_ts = 1005)", fmt(agg$query(log_query(service = "orders", from_ts = 1005))))
  show("count_by_level()", sprintf("%s=%d", LOG_LEVELS, agg$count_by_level()))
  show("query(from_ts = 10, to_ts = 5)", attempt(agg$query(log_query(from_ts = 10, to_ts = 5))))
  show("query(min_level = 'LOUD')", attempt(agg$query(log_query(min_level = "LOUD"))))
})
