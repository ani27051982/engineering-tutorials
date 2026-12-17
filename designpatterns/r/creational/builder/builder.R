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

#' Full URL of a request including its encoded query string.
#'
#' @param request An `http_request` from HttpRequestBuilder$build().
#' @return A string such as `"https://x.org/search?q=r%206&page=2"`.
request_full_url <- function(request) {
  q <- request$query
  if (length(q) == 0) return(request$url)
  pairs <- vapply(names(q), function(n) {
    paste0(utils::URLencode(n, reserved = TRUE), "=", utils::URLencode(q[[n]], reserved = TRUE))
  }, character(1))
  paste0(request$url, "?", paste(pairs, collapse = "&"))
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
