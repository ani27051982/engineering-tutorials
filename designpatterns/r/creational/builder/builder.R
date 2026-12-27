# Builder pattern: assemble an HttpRequest step by step with a fluent API and
# validate the whole thing once, in build(). The product (`http_request`) is a
# plain list, so it is immutable from the caller's point of view: R lists are
# copied on modification, which means a request returned by build() can never
# be changed by later calls on the builder.
#
# Author: Animesh Kumar Dubey

#' HTTP methods the builder accepts.
HTTP_METHODS <- c("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD")

#' Fluent builder for HTTP requests.
#'
#' Every setter returns the builder invisibly so calls can be chained with
#' `$`. Nothing is validated until `build()`, because a half-built request is
#' allowed to be temporarily invalid (e.g. body set before the method).
#'
#' @examples
#' req <- HttpRequestBuilder$new()$
#'   method("POST")$url("https://api.example.com/orders")$
#'   header("Content-Type", "application/json")$body("{}")$build()
HttpRequestBuilder <- R6::R6Class(
  "HttpRequestBuilder",
  public = list(
    #' @description Set the HTTP method (default "GET").
    #' @param value One of HTTP_METHODS, any case.
    #' @return The builder, invisibly.
    method = function(value) {
      private$method_value <- toupper(value)
      invisible(self)
    },

    #' @description Set the target URL (required).
    #' @param value Absolute http(s) URL.
    #' @return The builder, invisibly.
    url = function(value) {
      private$url_value <- value
      invisible(self)
    },

    #' @description Add or replace a header. Names are case-insensitive in
    #'   HTTP, so they are stored lower-cased to avoid duplicates.
    #' @param name Header name.
    #' @param value Header value (string).
    #' @return The builder, invisibly.
    header = function(name, value) {
      private$headers_value[[tolower(name)]] <- as.character(value)
      invisible(self)
    },

    #' @description Add a query parameter (kept in insertion order).
    #' @param name Parameter name.
    #' @param value Parameter value; converted to string.
    #' @return The builder, invisibly.
    query = function(name, value) {
      private$query_value[[name]] <- as.character(value)
      invisible(self)
    },

    #' @description Set the request body.
    #' @param value String body.
    #' @return The builder, invisibly.
    body = function(value) {
      private$body_value <- value
      invisible(self)
    },

    #' @description Set the timeout in milliseconds (default 30000).
    #' @param ms Positive whole number of milliseconds.
    #' @return The builder, invisibly.
    timeout = function(ms) {
      private$timeout_value <- ms
      invisible(self)
    },

    #' @description Validate and produce the immutable request.
    #' @return An object of class `http_request`.
    build = function() {
      if (!private$method_value %in% HTTP_METHODS) {
        private$fail(sprintf("unsupported method '%s'", private$method_value))
      }
      if (is.null(private$url_value) || !nzchar(private$url_value)) {
        private$fail("url is required")
      }
      if (!grepl("^https?://", private$url_value)) {
        private$fail("url must start with http:// or https://")
      }
      if (!is.null(private$body_value) && private$method_value %in% c("GET", "HEAD")) {
        private$fail(sprintf("%s requests must not have a body", private$method_value))
      }
      t <- private$timeout_value
      if (!is.numeric(t) || length(t) != 1 || is.na(t) || t <= 0 || t != floor(t)) {
        private$fail("timeout must be a positive whole number of milliseconds")
      }
      structure(
        list(
          method = private$method_value,
          url = private$url_value,
          headers = private$headers_value,
          query = private$query_value,
          body = private$body_value,
          timeout_ms = t
        ),
        class = "http_request"
      )
    }
  ),
  private = list(
    method_value = "GET",
    url_value = NULL,
    headers_value = list(),
    query_value = list(),
    body_value = NULL,
    timeout_value = 30000,
    # Every validation failure uses one condition class.
    fail = function(msg) stop(errorCondition(msg, class = "invalid_request_error"))
  )
)

#' Full URL of a request including its encoded query string, which goes after an
#' existing query and before a `#fragment` (a client never sends the fragment).
#'
#' @param request An `http_request` from HttpRequestBuilder$build().
#' @return A string such as `"https://x.org/search?q=r%206&page=2"`.
request_full_url <- function(request) {
  q <- request$query
  if (length(q) == 0) return(request$url)
  # repeated = TRUE: by default URLencode() leaves a value alone when it already
  # contains something like "%25", so "100%25&admin=1" would add a parameter.
  encode <- function(x) utils::URLencode(x, reserved = TRUE, repeated = TRUE)
  pairs <- vapply(names(q), function(n) paste0(encode(n), "=", encode(q[[n]])), character(1))
  fragment <- sub("^[^#]*", "", request$url)
  base <- sub("#.*$", "", request$url)
  separator <- if (grepl("?", base, fixed = TRUE)) "&" else "?"
  paste0(base, separator, paste(pairs, collapse = "&"), fragment)
}

#' Print an http_request as a one-line summary.
#'
#' @param x An `http_request`.
#' @param ... Ignored.
#' @return `x`, invisibly.
print.http_request <- function(x, ...) {
  cat(sprintf("<http_request %s %s timeout=%sms>\n", x$method, request_full_url(x), x$timeout_ms))
  invisible(x)
}

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Builder lesson: runs only when this file is executed.
#'
#' Builds an HTTP request step by step with the fluent HttpRequestBuilder,
#' prints the immutable product and shows the validation done in build().
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript creational/builder/builder.R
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

  cat("== Builder ==\n")
  req <- HttpRequestBuilder$new()$
    method("post")$url("https://api.example.com/orders")$
    header("Content-Type", "application/json")$
    query("dry run", "yes")$body("{\"sku\": \"A1\"}")$timeout(5000)$build()
  show("POST with header, query, body, timeout: method", req$method)
  show("request_full_url(req)", request_full_url(req))
  show("names(req$headers)", names(req$headers))
  cat("print(req) -> "); print(req)
  # Defaults: GET with a 30000 ms timeout and no query string.
  get <- HttpRequestBuilder$new()$url("https://example.com")$build()
  show("only url() set: method / timeout_ms", c(get$method, get$timeout_ms))
  # The product is a plain list: changing the builder later cannot touch it.
  b <- HttpRequestBuilder$new()$url("https://example.com/a")
  first <- b$build()
  b$url("https://example.com/b")
  show("build(), then url('/b') on the builder; first$url", first$url)
  # Error paths: everything is validated once, in build().
  show("GET with a body", attempt(HttpRequestBuilder$new()$url("https://x.org")$body("x")$build()))
  show("no url", attempt(HttpRequestBuilder$new()$build()))
  show("timeout(-1)", attempt(HttpRequestBuilder$new()$url("https://x.org")$timeout(-1)$build()))
})
