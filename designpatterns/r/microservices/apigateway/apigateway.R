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
      request_id <- private$next_id()
      request$headers <- c(if (is.null(request$headers)) list() else request$headers,
                           list(`x-request-id` = request_id))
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
            http_response(status, conditionMessage(e))
          }
        )
      }
      response$headers[["x-request-id"]] <- request_id
      response
    }
  ),
  private = list(routes = list(), handlers = list(), next_id = NULL)
)
