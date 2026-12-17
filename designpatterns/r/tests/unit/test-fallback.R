# Unit tests: FallbackChain (primary -> last known good -> static default).
#
# Author: Animesh Kumar Dubey

test_that("a primary success is returned with source primary and cached", {
  chain <- FallbackChain$new(function(user) paste0("recs-", user))
  expect_equal(chain$get("u1"), list(value = "recs-u1", source = "primary"))
  expect_equal(chain$cached("u1"), "recs-u1")
  expect_null(chain$cached("u2"))
})

test_that("a failure serves the cache, then the default, which is not cached", {
  healthy <- TRUE
  chain <- FallbackChain$new(function(user) if (healthy) paste0("recs-", user) else stop("engine down"),
                             function() "bestsellers")
  chain$get("u1")
  healthy <- FALSE
  expect_equal(chain$get("u1"), list(value = "recs-u1", source = "cache"))
  expect_equal(chain$get("u2"), list(value = "bestsellers", source = "default"))
  expect_null(chain$cached("u2"))
})

test_that("each primary success replaces the cached value", {
  version <- 1
  chain <- FallbackChain$new(function(user) if (version > 0) paste0(user, "-v", version) else stop("down"))
  chain$get("u1")
  version <- 2
  chain$get("u1")
  version <- 0
  expect_equal(chain$get("u1")$value, "u1-v2")
})

test_that("no fallback left is an error listing every step", {
  chain <- FallbackChain$new(function(user) stop("engine down"))
  err <- tryCatch(chain$get("u1"), no_fallback_left_error = function(e) e)
  expect_s3_class(err, "no_fallback_left_error")
  expect_equal(err$key, "u1")
  expect_equal(names(err$failures), c("primary", "cache", "default"))
  expect_match(conditionMessage(err), "engine down")
})

test_that("a failing default moves on to the error", {
  chain <- FallbackChain$new(function(user) stop("down"), function() stop("defaults store down"))
  err <- tryCatch(chain$get("u1"), no_fallback_left_error = function(e) e)
  expect_equal(err$failures[["default"]], "defaults store down")
})
