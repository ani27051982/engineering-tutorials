# Unit tests: API Gateway (routing, forwarding, error mapping).
#
# Author: Animesh Kumar Dubey

routes <- list(c("/users", "user-service"), c("/users/admin", "admin-service"), c("/", "web"))

test_that("longest prefix wins on segment boundaries", {
  expect_equal(match_route(routes, "/users/42"), "user-service")
  expect_equal(match_route(routes, "/users/admin/x"), "admin-service")
  expect_equal(match_route(routes, "/usersx"), "web")
  expect_equal(match_route(routes[1:2], "/usersx"), "404")
  expect_equal(match_route(list(), "/"), "404")
})

test_that("route order in the table does not matter", {
  expect_equal(match_route(rev(routes), "/users/admin"), "admin-service")
})

test_that("gateway forwards to the handler and adds a request id", {
  gw <- ApiGateway$new()
  gw$add_route("/users", "user-service")
  seen <- NULL
  gw$register_service("user-service", function(req) {
    seen <<- req
    http_response(200L, paste("user", sub("^/users/", "", req$path)))
  })
  res <- gw$handle(list(method = "GET", path = "/users/7"))
  expect_equal(res$status, 200L)
  expect_equal(res$body, "user 7")
  expect_equal(seen$headers[["x-request-id"]], "req-1")
  expect_equal(res$headers[["x-request-id"]], "req-1")
  expect_equal(gw$handle(list(path = "/users/8"))$headers[["x-request-id"]], "req-2")
})

test_that("unknown path is 404, missing handler and crashing handler are 502", {
  gw <- ApiGateway$new(request_id_generator = function() "fixed")
  gw$add_route("/a", "svc-a")$add_route("/b", "svc-b")
  gw$register_service("svc-b", function(req) stop("db down"))
  expect_equal(gw$handle(list(path = "/zzz"))$status, 404L)
  expect_equal(gw$handle(list(path = "/a"))$status, 502L)
  res <- gw$handle(list(path = "/b"))
  expect_equal(res$status, 502L)
  expect_equal(res$body, "service svc-b unavailable") # not "db down"
  expect_equal(res$headers[["x-request-id"]], "fixed")
})

test_that("an error carrying a status keeps that status", {
  gw <- ApiGateway$new()
  gw$add_route("/", "svc")
  gw$register_service("svc", function(req) stop(errorCondition("busy", status = 503L)))
  expect_equal(gw$handle(list(path = "/x"))$status, 503L)
})

test_that("add_route normalises trailing slashes and validates the prefix", {
  gw <- ApiGateway$new()
  gw$add_route("/users/", "u")
  expect_equal(gw$route("/users/1"), "u")
  gw$add_route("/users", "u2") # same prefix: replaces
  expect_equal(gw$route("/users"), "u2")
  expect_error(gw$add_route("users", "x"), class = "invalid_route_error")
})
