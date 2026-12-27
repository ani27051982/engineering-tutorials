# API Gateway pattern: a single entry point that routes each request to the
# right backend service, and adds cross-cutting concerns in one place (here:
# a request id header and mapping backend failures to HTTP status codes).
#
# Routing rule (fixtures/regression/apigateway.json):
#   * a prefix matches a path when path == prefix or path starts with
#     prefix + "/" -- i.e. only on path-segment boundaries, so "/users" does
#     NOT match "/usersx";
#   * "/" is a catch-all that matches every path;
#   * the longest matching prefix wins; no match -> "404".
#
# Everything is in-process: a "service" is an R function(request) -> response.
# R's standard library has no HTTP server, so unlike Java/Python/Node/Go there
# is no localhost HTTP test here (see the language README).
#
# Author: Animesh Kumar Dubey

#' Does `prefix` match `path` on a segment boundary?
#'
#' @param prefix Route prefix, e.g. "/users" or "/".
#' @param path Request path, e.g. "/users/42".
#' @return Logical.
prefix_matches <- function(prefix, path) {
  prefix == "/" || path == prefix || startsWith(path, paste0(prefix, "/"))
}

#' Resolve a path against a route table (pure function, O(routes)).
#'
#' @param routes List of c(prefix, service) pairs (or 2-element lists).
#' @param path Request path.
#' @return Service name, or "404" when nothing matches.
#' @examples
#' match_route(list(c("/users", "user-service"), c("/", "web")), "/users/1")
match_route <- function(routes, path) {
  best <- "404"
  best_len <- -1L
  for (r in routes) {
    prefix <- r[[1]]
    if (prefix_matches(prefix, path) && nchar(prefix) > best_len) {
      best <- r[[2]]
      best_len <- nchar(prefix)
    }
  }
  best
}

#' Build a response list.
#'
#' @param status HTTP status code (integer).
#' @param body Body (string).
#' @param headers Named list of headers.
#' @return List with status, headers, body.
http_response <- function(status, body = "", headers = list()) {
  list(status = as.integer(status), headers = headers, body = body)
}

#' In-process API gateway.
#'
#' Error mapping when a handler fails: if the condition carries a `status`
#' field (e.g. a circuit breaker's 503) that status is used, otherwise 502
#' Bad Gateway. The gateway itself never crashes because a backend did.
ApiGateway <- R6::R6Class(
  "ApiGateway",
  public = list(
    #' @description Create a gateway.
    #' @param request_id_generator function() returning a new request id;
    #'   injected so tests are deterministic (default "req-1", "req-2", ...).
    initialize = function(request_id_generator = NULL) {
      if (is.null(request_id_generator)) {
        counter <- 0L
        request_id_generator <- function() {
          counter <<- counter + 1L
          paste0("req-", counter)
        }
      }
      private$next_id <- request_id_generator
    },

    #' @description Add (or replace) a route. A trailing "/" on the prefix is
    #'   dropped so "/users/" and "/users" mean the same route.
    #' @param prefix Path prefix starting with "/".
    #' @param service Service name.
    #' @return The gateway, invisibly.
    add_route = function(prefix, service) {
      if (!startsWith(prefix, "/")) stop(errorCondition("route prefix must start with '/'", class = "invalid_route_error"))
      prefix <- sub("/+$", "", prefix)
      if (prefix == "") prefix <- "/" # "/" (or "//") is the catch-all
      private$routes[[prefix]] <- c(prefix, service)
      invisible(self)
    },

    #' @description Register the handler that implements a service.
    #' @param service Service name.
    #' @param handler function(request) returning http_response().
    #' @return The gateway, invisibly.
    register_service = function(service, handler) {
      if (!is.function(handler)) stop("handler must be a function")
      private$handlers[[service]] <- handler
      invisible(self)
    },

    #' @description Which service would handle this path?
    #' @param path Request path.
    #' @return Service name or "404".
    route = function(path) match_route(unname(private$routes), path),

    #' @description Handle a request end to end.
    #' @param request List with `path`, optional `method`, `headers`, `body`.
    #' @return http_response() list; always carries `x-request-id`.
    handle = function(request) {
      headers <- if (is.null(request$headers)) list() else request$headers
      # Keep the client's id (whatever the spelling of the header), so that one
      # id follows the request through every service.
      given <- tolower(names(headers)) == "x-request-id"
      request_id <- if (any(given)) headers[given][[1]] else ""
      if (!nzchar(request_id)) request_id <- private$next_id()
      if (length(headers)) headers <- headers[!given]
      request$headers <- c(headers, list(`x-request-id` = request_id))
      service <- self$route(request$path)
      response <- if (service == "404") {
        http_response(404L, "Not Found")
      } else if (is.null(private$handlers[[service]])) {
        http_response(502L, sprintf("no handler registered for %s", service))
      } else {
        tryCatch(
          private$handlers[[service]](request),
          error = function(e) {
            status <- if (is.null(e$status)) 502L else e$status
            # Not conditionMessage(e): it can name hosts, tables or queries. That
            # belongs in the service's own log, not in an answer to the outside.
            http_response(status, sprintf("service %s unavailable", service))
          }
        )
      }
      own <- response$headers[tolower(names(response$headers)) != "x-request-id"]
      response$headers <- c(own, list(`x-request-id` = request_id))
      response
    }
  ),
  private = list(routes = list(), handlers = list(), next_id = NULL)
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the API Gateway lesson: runs only when this file is executed.
#'
#' Routes requests by longest matching prefix to in-process service handlers,
#' stamps a request id on every response and maps failures to HTTP statuses.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript microservices/apigateway/apigateway.R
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

  cat("== API Gateway ==\n")
  gateway <- ApiGateway$new()
  gateway$add_route("/orders", "orders")$add_route("/orders/export", "exports")
  gateway$add_route("/users/", "users")$add_route("/billing", "billing")
  gateway$register_service("orders", function(req) http_response(200L, sprintf("orders saw %s", req$path)))
  gateway$register_service("exports", function(req) http_response(200L, "csv export"))
  gateway$register_service("users", function(req) stop("users db timeout"))
  call <- function(path) {
    r <- gateway$handle(list(method = "GET", path = path))
    sprintf("%d %s [x-request-id %s]", r$status, r$body, r$headers[["x-request-id"]])
  }
  show("route('/orders/42')", gateway$route("/orders/42"))
  # Longest prefix wins, and only on a path-segment boundary.
  show("route('/orders/export/today')", gateway$route("/orders/export/today"))
  show("route('/ordersXYZ') (not a segment match)", gateway$route("/ordersXYZ"))
  show("GET /orders/42", call("/orders/42"))
  show("GET /orders/export", call("/orders/export"))
  show("GET /users/7 (handler fails)", call("/users/7"))
  show("GET /billing (route but no handler)", call("/billing"))
  show("GET /nowhere", call("/nowhere"))
  show("add_route('orders', ...)", attempt(gateway$add_route("orders", "x")))
})
