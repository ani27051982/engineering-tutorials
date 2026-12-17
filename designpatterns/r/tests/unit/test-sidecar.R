# Unit tests: Sidecar (auth, request ids, one GET retry, metrics, log).
#
# Author: Animesh Kumar Dubey

#' An app that records the last request it saw and answers `status`.
recording_app <- function(status = 200L) {
  env <- new.env()
  env$calls <- 0L
  env$app <- function(request) {
    env$calls <- env$calls + 1L
    env$last <- request
    http_response(status, "body")
  }
  env
}

test_that("it adds a bearer token and a generated request id", {
  a <- recording_app()
  s <- Sidecar$new(a$app, SidecarConfig("s3cret", TRUE))
  res <- s$handle(list(method = "GET", path = "/orders"))
  expect_equal(a$last$headers$authorization, "Bearer s3cret")
  expect_equal(a$last$headers[["x-request-id"]], "req-1")
  expect_equal(res$headers[["x-request-id"]], "req-1")
})

test_that("the token replaces the caller's authorization in any spelling", {
  a <- recording_app()
  s <- Sidecar$new(a$app, SidecarConfig("platform"))
  s$handle(list(method = "GET", path = "/", headers = list(Authorization = "Bearer user")))
  expect_equal(a$last$headers, list(`x-request-id` = "req-1", authorization = "Bearer platform"))
})

test_that("an empty token passes the caller's headers through", {
  a <- recording_app()
  s <- Sidecar$new(a$app, SidecarConfig(""))
  s$handle(list(method = "GET", path = "/", headers = list(authorization = "Bearer user")))
  expect_equal(a$last$headers$authorization, "Bearer user")
})

test_that("the generator advances only when an id is generated", {
  s <- Sidecar$new(recording_app()$app)
  s$handle(list(method = "GET", path = "/", headers = list(`x-request-id` = "mine")))
  s$handle(list(method = "GET", path = "/", headers = list(`x-request-id` = "")))
  expect_equal(s$log(), c("mine GET / -> 200 attempts=1", "req-1 GET / -> 200 attempts=1"))
})

test_that("an injected generator is used", {
  s <- Sidecar$new(recording_app()$app, request_id_generator = function() "fixed")
  expect_equal(s$handle(list(method = "GET", path = "/"))$headers[["x-request-id"]], "fixed")
})

test_that("a failed GET is retried once, with no retry when it is off", {
  a <- recording_app(500L)
  s <- Sidecar$new(a$app, SidecarConfig("", TRUE))
  expect_equal(s$handle(list(method = "GET", path = "/x"))$status, 500L)
  expect_equal(a$calls, 2L)
  s$reconfigure(SidecarConfig("", FALSE))
  s$handle(list(method = "GET", path = "/x"))
  expect_equal(a$calls, 3L)
  expect_equal(s$metrics(), list(list(route = "GET /x", count = 2L, errors = 2L)))
})

test_that("a 4xx is not a failure: no retry and no error counted", {
  a <- recording_app(404L)
  s <- Sidecar$new(a$app)
  s$handle(list(method = "GET", path = "/missing"))
  expect_equal(a$calls, 1L)
  expect_equal(s$metrics()[[1]]$errors, 0L)
})

test_that("an app error becomes a 502 and is retried for GET", {
  calls <- 0L
  s <- Sidecar$new(function(request) { calls <<- calls + 1L; stop("db down") })
  res <- s$handle(list(method = "GET", path = "/"))
  expect_equal(res$status, 502L)
  expect_equal(res$body, "app error: db down")
  expect_equal(calls, 2L)
})

test_that("a missing method is treated as GET, like the API gateway", {
  s <- Sidecar$new(recording_app()$app)
  s$handle(list(path = "/"))
  expect_equal(s$metrics()[[1]]$route, "GET /")
})

test_that("reconfigure changes the config but keeps the same app", {
  a <- recording_app()
  s <- Sidecar$new(a$app, SidecarConfig("old"))
  s$reconfigure(SidecarConfig("new", FALSE))
  expect_equal(s$config(), SidecarConfig("new", FALSE))
  s$handle(list(method = "GET", path = "/"))
  expect_equal(a$last$headers$authorization, "Bearer new")
})

test_that("bad arguments are rejected", {
  expect_error(Sidecar$new("not a function"))
  expect_error(Sidecar$new(recording_app()$app, list(auth_token = "x")))
  expect_error(SidecarConfig(1))
})
