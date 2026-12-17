# Unit tests: Singleton (AppConfig).
#
# Author: Animesh Kumar Dubey

test_that("get_app_config returns the very same instance every time", {
  reset_app_config_for_tests()
  a <- get_app_config()
  b <- get_app_config()
  expect_identical(a, b)
  a$set("feature_x", TRUE)
  expect_true(b$get("feature_x")) # shared state through either handle
})

test_that("instance is created lazily with defaults", {
  reset_app_config_for_tests()
  expect_null(.app_config_state$instance)
  cfg <- get_app_config()
  expect_equal(cfg$get("log_level"), "INFO")
  expect_equal(cfg$keys(), sort(names(default_app_config())))
})

test_that("direct construction is refused", {
  expect_error(AppConfig$new(), class = "singleton_construction_error")
  expect_error(AppConfig$new(token = new.env()), class = "singleton_construction_error")
})

test_that("get returns default for missing keys and set validates input", {
  reset_app_config_for_tests()
  cfg <- get_app_config()
  expect_equal(cfg$get("missing", default = 42), 42)
  expect_false(cfg$has("missing"))
  expect_error(cfg$set("", 1), "non-empty")
  expect_error(cfg$set("k", NULL), "unset")
  cfg$set("k", 1)$unset("k")
  expect_false(cfg$has("k"))
})

test_that("reset gives a fresh instance (test isolation)", {
  reset_app_config_for_tests()
  first <- get_app_config()
  first$set("leaky", "yes")
  reset_app_config_for_tests()
  second <- get_app_config()
  expect_false(identical(first, second))
  expect_false(second$has("leaky"))
})
