# Sidecar pattern: cross-cutting concerns in a proxy deployed next to the app.
#
# The application handler only knows its business. What every service needs
# (a credential, a request id, a retry of failed reads, per-route metrics)
# lives in a Sidecar that receives each request first, decorates it, calls the
# app and records what happened. In Kubernetes the sidecar is a second
# container in the same pod (Envoy, Linkerd's proxy); here it is an R6 object
# wrapping a function, which keeps the idea and drops the networking.
#
# Because the concerns live outside the app, they change without touching it:
# reconfigure() rotates the token or turns retries off while the very same app
# function keeps serving.
#
# Uses http_response() from microservices/apigateway/apigateway.R (loaded
# before this file). Rules: designpatterns/contracts/microservices_deployment.md
# and fixtures/regression/sidecar.json.
#
# Author: Animesh Kumar Dubey

#' Header names, lower-case like the API gateway lesson.
SIDECAR_REQUEST_ID_HEADER <- "x-request-id"
#' @rdname SIDECAR_REQUEST_ID_HEADER
AUTHORIZATION_HEADER <- "authorization"

#' What the platform team controls, separately from the app.
#'
#' @param auth_token Credential sent as `authorization: Bearer <token>`;
#'   `""` means no credential is added.
#' @param retry_idempotent Retry a failed GET once.
#' @return A list of class `sidecar_config`.
SidecarConfig <- function(auth_token = "", retry_idempotent = TRUE) {
  stopifnot(is.character(auth_token), length(auth_token) == 1,
            is.logical(retry_idempotent), length(retry_idempotent) == 1)
  structure(list(auth_token = auth_token, retry_idempotent = retry_idempotent),
            class = "sidecar_config")
}

#' Value of a header, matching the name case-insensitively (a client may send
#' "X-Request-Id" while the platform uses "x-request-id").
#'
#' @param headers Named list of headers (or NULL).
#' @param name Header name.
#' @return The first matching value, or NULL.
header_value <- function(headers, name) {
  hit <- which(tolower(names(headers)) == tolower(name))
  if (length(hit) == 0) NULL else headers[[hit[[1]]]]
}

#' Headers without any spelling of `name`, so setting it never duplicates it.
#'
#' @param headers Named list of headers (or NULL).
#' @param name Header name.
#' @return Named list.
without_header <- function(headers, name) {
  if (length(headers) == 0) return(list())
  headers[tolower(names(headers)) != tolower(name)]
}

#' Text with spaces, control characters and the Unicode line separators written
#' as %XX. The caller chooses the path; written raw,
#' "/x\\nreq-9 GET /admin -> 200" would add a line to the log that no request
#' ever made.
#'
#' @param text One string.
#' @return The string, safe to put on a log line.
sidecar_log_safe <- function(text) {
  text <- iconv(text, "UTF-8", "UTF-8", sub = "byte") # an invalid byte becomes "<ff>"
  safe <- vapply(utf8ToInt(text), function(code) {
    ch <- intToUtf8(code)
    unsafe <- code <= 32L || (code >= 127L && code <= 159L) || code %in% c(0x2028L, 0x2029L)
    if (unsafe) paste(sprintf("%%%02X", as.integer(charToRaw(ch))), collapse = "") else ch
  }, character(1))
  paste(safe, collapse = "")
}

#' A proxy that adds auth, request ids, one GET retry and metrics to an app.
#'
#' @examples
#' app <- function(request) http_response(200L, request$headers$authorization)
#' s <- Sidecar$new(app, SidecarConfig("s3cret"))
#' s$handle(list(method = "GET", path = "/orders"))$body # "Bearer s3cret"
Sidecar <- R6::R6Class(
  "Sidecar",
  public = list(
    #' @description Wrap `app`; the app function itself is never modified.
    #' @param app function(request) returning http_response().
    #' @param config A SidecarConfig().
    #' @param request_id_generator function() making ids for requests that
    #'   arrive without one; default "req-1", "req-2", ... (advances only when
    #'   an id is actually generated).
    initialize = function(app, config = SidecarConfig(), request_id_generator = NULL) {
      if (!is.function(app)) stop("app must be a function")
      if (!inherits(config, "sidecar_config")) stop("config must come from SidecarConfig()")
      if (is.null(request_id_generator)) {
        counter <- 0L
        request_id_generator <- function() {
          counter <<- counter + 1L
          paste0("req-", counter)
        }
      }
      private$app <- app
      private$current <- config
      private$next_id <- request_id_generator
      # Created here, not as field defaults, so instances never share them.
      private$counts <- list()
      private$lines <- character()
    },

    #' @description The configuration in force.
    #' @return A SidecarConfig().
    config = function() private$current,

    #' @description Replace the configuration; only later requests see it.
    #' @param config A SidecarConfig().
    #' @return The sidecar, invisibly.
    reconfigure = function(config) {
      if (!inherits(config, "sidecar_config")) stop("config must come from SidecarConfig()")
      private$current <- config
      invisible(self)
    },

    #' @description Forward `request` to the app with the configured concerns.
    #'   Never fails: an error from the app becomes `502 app error: <message>`.
    #' @param request List with `path`, optional `method` (default "GET"),
    #'   `headers` (named list) and `body`.
    #' @return http_response() list carrying `x-request-id`.
    handle = function(request) {
      # Read the config once so one request never sees half of a reconfigure.
      config <- private$current
      method <- if (is.null(request$method)) "GET" else request$method
      request_id <- header_value(request$headers, SIDECAR_REQUEST_ID_HEADER)
      if (is.null(request_id) || !is_valid_correlation_id(request_id)) request_id <- private$next_id()

      headers <- without_header(request$headers, SIDECAR_REQUEST_ID_HEADER)
      headers[[SIDECAR_REQUEST_ID_HEADER]] <- request_id
      if (nzchar(config$auth_token)) {
        # The platform owns the credential, so it replaces whatever the caller sent.
        headers <- without_header(headers, AUTHORIZATION_HEADER)
        headers[[AUTHORIZATION_HEADER]] <- paste("Bearer", config$auth_token)
      }
      forwarded <- request
      forwarded$headers <- headers

      # Only GET is retried: it is safe and idempotent. Retrying a POST that
      # failed after the app had already acted would do it twice.
      max_attempts <- if (isTRUE(config$retry_idempotent) && identical(method, "GET")) 2L else 1L
      attempts <- 0L
      repeat {
        attempts <- attempts + 1L
        response <- private$call_app(forwarded)
        if (response$status < 500L || attempts >= max_attempts) break
      }

      route <- paste(method, request$path)
      old <- private$counts[[route]]
      if (is.null(old)) old <- c(0L, 0L)
      # Counted per request, not per attempt: a retried read is one request.
      private$counts[[route]] <- old + c(1L, if (response$status >= 500L) 1L else 0L)
      private$lines <- c(private$lines, sprintf("%s %s %s -> %d attempts=%d",
                                                request_id, sidecar_log_safe(method),
                                                sidecar_log_safe(request$path),
                                                response$status, attempts))
      response$headers <- without_header(response$headers, SIDECAR_REQUEST_ID_HEADER)
      response$headers[[SIDECAR_REQUEST_ID_HEADER]] <- request_id
      response
    },

    #' @description Counters per "<METHOD> <path>", sorted by route.
    #' @return List of list(route, count, errors).
    metrics = function() {
      # method = "radix" sorts by bytes, like the other languages, instead of
      # by the current locale's collation.
      routes <- sort(as.character(names(private$counts)), method = "radix")
      lapply(routes, function(r) {
        list(route = r, count = private$counts[[r]][[1]], errors = private$counts[[r]][[2]])
      })
    },

    #' @description One line per request: "<id> <METHOD> <path> -> <status> attempts=<n>".
    #' @return Character vector, oldest first.
    log = function() private$lines
  ),
  private = list(
    app = NULL, current = NULL, next_id = NULL, counts = NULL, lines = NULL,

    # The proxy must answer every request, so an app error becomes a 502.
    call_app = function(request) {
      tryCatch(private$app(request),
               error = function(e) http_response(502L, paste("app error:", conditionMessage(e))))
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Sidecar lesson: runs only when this file is executed.
#'
#' Puts a Sidecar next to a tiny app: it adds a request id and an auth header,
#' retries one failed GET, keeps per-route metrics and a log, and turns app
#' crashes into 502s, without any change to the app itself.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/sidecar/sidecar.R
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

  cat("== Sidecar ==\n")
  calls <- 0
  app <- function(request) {
    calls <<- calls + 1
    if (request$path == "/flaky" && calls %% 2 == 1) return(http_response(503L, "busy"))
    if (request$path == "/crash") stop("null pointer")
    http_response(200L, sprintf("auth=%s id=%s", request$headers[["authorization"]], request$headers[["x-request-id"]]))
  }
  sidecar <- Sidecar$new(app, SidecarConfig(auth_token = "s3cret"))
  r <- sidecar$handle(list(method = "GET", path = "/orders", headers = list()))
  show("GET /orders (app sees headers it never set)", sprintf("%d %s", r$status, r$body))
  # A caller's own request id is kept, not replaced.
  r <- sidecar$handle(list(method = "GET", path = "/orders", headers = list(`X-Request-Id` = "abc")))
  show("GET /orders with X-Request-Id: abc", sprintf("%d %s", r$status, r$headers[["x-request-id"]]))
  # GET is idempotent, so one retry hides the first 503.
  r <- sidecar$handle(list(method = "GET", path = "/flaky", headers = list()))
  show("GET /flaky (503, then retried)", r$status)
  calls <- 0
  r <- sidecar$handle(list(method = "POST", path = "/flaky", headers = list()))
  show("POST /flaky (never retried)", r$status)
  r <- sidecar$handle(list(method = "GET", path = "/crash", headers = list()))
  show("GET /crash", sprintf("%d %s", r$status, r$body))
  show("metrics()", vapply(sidecar$metrics(), function(m) sprintf("%s count=%d errors=%d", m$route, m$count, m$errors), ""))
  cat("log() ->\n"); cat(paste0("  ", sidecar$log()), sep = "\n")
  show("SidecarConfig(auth_token = 42)", attempt(SidecarConfig(auth_token = 42)))
})
