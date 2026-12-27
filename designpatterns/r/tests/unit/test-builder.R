# Unit tests: Builder (HttpRequestBuilder).
#
# Author: Animesh Kumar Dubey

test_that("defaults: GET, 30 s timeout, no body", {
  req <- HttpRequestBuilder$new()$url("https://example.com")$build()
  expect_s3_class(req, "http_request")
  expect_equal(req$method, "GET")
  expect_equal(req$timeout_ms, 30000)
  expect_null(req$body)
})

test_that("all parts are assembled through the fluent API", {
  req <- HttpRequestBuilder$new()$method("post")$url("https://api.example.com/orders")$
    header("Content-Type", "application/json")$query("dry_run", TRUE)$
    body("{\"sku\":\"A\"}")$timeout(5000)$build()
  expect_equal(req$method, "POST")
  expect_equal(req$headers[["content-type"]], "application/json")
  expect_equal(req$query$dry_run, "TRUE")
  expect_equal(req$timeout_ms, 5000)
  expect_equal(req$body, "{\"sku\":\"A\"}")
})

test_that("missing url fails", {
  expect_error(HttpRequestBuilder$new()$build(), class = "invalid_request_error")
  expect_error(HttpRequestBuilder$new()$build(), "url is required")
})

test_that("body on GET or HEAD fails", {
  expect_error(HttpRequestBuilder$new()$url("https://x.org")$body("x")$build(), "must not have a body")
  expect_error(HttpRequestBuilder$new()$method("HEAD")$url("https://x.org")$body("x")$build(),
               class = "invalid_request_error")
})

test_that("bad method, url scheme and timeout fail", {
  b <- function() HttpRequestBuilder$new()$url("https://x.org")
  expect_error(b()$method("FETCH")$build(), "unsupported method")
  expect_error(HttpRequestBuilder$new()$url("ftp://x.org")$build(), "http")
  expect_error(b()$timeout(0)$build(), "timeout")
  expect_error(b()$timeout(1.5)$build(), "timeout")
})

test_that("header names are case-insensitive (last write wins)", {
  req <- HttpRequestBuilder$new()$url("https://x.org")$header("Accept", "a")$header("ACCEPT", "b")$build()
  expect_equal(length(req$headers), 1)
  expect_equal(req$headers$accept, "b")
})

test_that("query string is encoded in insertion order", {
  req <- HttpRequestBuilder$new()$url("https://x.org/search")$query("q", "r 6")$query("page", 2)$build()
  expect_equal(request_full_url(req), "https://x.org/search?q=r%206&page=2")
  expect_output(print(req), "GET https://x.org/search\\?q=r%206&page=2")
})

test_that("a built request is not changed by later builder calls", {
  b <- HttpRequestBuilder$new()$url("https://x.org")
  first <- b$build()
  b$header("X-Later", "1")$url("https://y.org")
  expect_equal(first$url, "https://x.org")
  expect_length(first$headers, 0)
})

test_that("a value that already looks encoded cannot add a parameter", {
  req <- HttpRequestBuilder$new()$url("https://x.org/")$query("q", "100%25&admin=1")$build()
  expect_equal(request_full_url(req), "https://x.org/?q=100%2525%26admin%3D1")
  req <- HttpRequestBuilder$new()$url("https://x.org/")$query("q", "a%26b")$build()
  expect_equal(request_full_url(req), "https://x.org/?q=a%2526b")
})

test_that("the query joins an existing one and stays before the fragment", {
  full <- function(url) request_full_url(HttpRequestBuilder$new()$url(url)$query("b", "2")$build())
  expect_equal(full("https://x.org/?a=1"), "https://x.org/?a=1&b=2")
  expect_equal(full("https://x.org/#top?x"), "https://x.org/?b=2#top?x")
})
