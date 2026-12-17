# Unit tests: StranglerRouter (shadow, migrate, rollback, longest prefix).
#
# Author: Animesh Kumar Dubey

legacy <- function(request) http_response(200L, paste0("legacy:", request$path))
modern <- function(request) http_response(200L, paste0("modern:", request$path))

test_that("everything goes to legacy at first", {
  r <- StranglerRouter$new(legacy, modern)
  expect_equal(r$route("/orders"), LEGACY)
  expect_equal(r$handle(list(method = "GET", path = "/orders"))$body, "legacy:/orders")
  expect_equal(r$routes(), character())
})

test_that("migrate sends a prefix and its sub-paths to modern", {
  r <- StranglerRouter$new(legacy, modern)
  r$migrate("/orders")
  expect_equal(r$route("/orders"), MODERN)
  expect_equal(r$handle(list(method = "POST", path = "/orders/7"))$body, "modern:/orders/7")
  expect_equal(r$route("/users"), LEGACY)
})

test_that("the longest prefix decides", {
  r <- StranglerRouter$new(legacy, modern)
  r$migrate("/orders")
  r$shadow("/orders/export")
  expect_equal(r$route("/orders/export/csv"), LEGACY)
  expect_equal(r$route("/orders/1"), MODERN)
  expect_equal(r$routes(), c("/orders=migrated", "/orders/export=shadow"))
})

test_that("'/' is the catch-all: the strangling is complete", {
  r <- StranglerRouter$new(legacy, modern)
  r$migrate("/")
  expect_equal(r$route("/anything/at/all"), MODERN)
})

test_that("shadow answers from legacy and records only differences", {
  r <- StranglerRouter$new(legacy, function(request) {
    if (request$path == "/same") legacy(request) else http_response(500L, "boom")
  })
  r$shadow("/same")
  r$shadow("/broken")
  expect_equal(r$handle(list(method = "GET", path = "/same"))$body, "legacy:/same")
  expect_equal(r$handle(list(method = "GET", path = "/broken"))$body, "legacy:/broken")
  expect_equal(r$mismatches(), "GET /broken legacy=200:legacy:/broken modern=500:boom")
})

test_that("a modern error in shadow mode is recorded, not raised", {
  r <- StranglerRouter$new(legacy, function(request) stop("crash"))
  r$shadow("/x")
  expect_equal(r$handle(list(method = "GET", path = "/x"))$status, 200L)
  expect_equal(r$mismatches(), "GET /x legacy=200:legacy:/x modern=error")
})

test_that("shadow then migrate, and rollback returns to legacy", {
  r <- StranglerRouter$new(legacy, modern)
  r$shadow("/orders")
  r$migrate("/orders")
  expect_equal(r$route("/orders"), MODERN)
  r$rollback("/orders")
  expect_equal(r$route("/orders"), LEGACY)
})

test_that("invalid and conflicting steps are strangler_errors", {
  r <- StranglerRouter$new(legacy, modern)
  expect_error(r$migrate("orders"), class = "strangler_error")
  expect_error(r$migrate("/orders/"), class = "strangler_error")
  expect_error(r$rollback("/orders"), class = "strangler_error")
  r$migrate("/orders")
  expect_error(r$migrate("/orders"), class = "strangler_error")
  expect_error(r$shadow("/orders"), class = "strangler_error")
  expect_equal(r$routes(), "/orders=migrated")
})
