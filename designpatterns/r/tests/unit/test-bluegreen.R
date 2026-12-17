# Unit tests: BlueGreenDeployment (deploy, two-phase switch, rollback).
#
# Author: Animesh Kumar Dubey

svc <- function(version, health = 200L) {
  force(version)
  function(request) http_response(if (request$path == "/health") health else 200L, version)
}

test_that("blue starts live and green empty", {
  d <- BlueGreenDeployment$new("v1", svc("v1"))
  expect_equal(c(d$live(), d$idle()), c(BLUE, GREEN))
  expect_equal(c(d$version_of(BLUE), d$version_of(GREEN)), c("v1", ""))
  expect_error(d$version_of("red"), class = "deployment_error")
})

test_that("deploy goes to the idle side and users see nothing", {
  d <- BlueGreenDeployment$new("v1", svc("v1"))
  expect_equal(d$deploy("v2", svc("v2")), GREEN)
  expect_equal(d$handle(list(path = "/"))$body, "v1")
})

test_that("switch_over flips traffic and rollback flips back and forth", {
  d <- BlueGreenDeployment$new("v1", svc("v1"))
  d$deploy("v2", svc("v2"))
  expect_equal(d$switch_over(), GREEN)
  expect_equal(d$handle(list(path = "/"))$body, "v2")
  expect_equal(d$rollback(), BLUE)
  expect_equal(d$rollback(), GREEN)
})

test_that("the two phases are visible and guarded", {
  d <- BlueGreenDeployment$new("v1", svc("v1"))
  d$deploy("v2", svc("v2"))
  expect_equal(d$begin_switch(), GREEN)
  expect_true(d$is_switching())
  expect_equal(d$handle(list(path = "/"))$body, "v1") # still the old side
  expect_error(d$deploy("v3", svc("v3")), class = "deployment_error")
  expect_error(d$begin_switch(), class = "deployment_error")
  expect_error(d$rollback(), class = "deployment_error")
  expect_equal(d$complete_switch(), GREEN)
  expect_false(d$is_switching())
})

test_that("abort keeps the old version live", {
  d <- BlueGreenDeployment$new("v1", svc("v1"))
  d$deploy("v2", svc("v2"))
  d$begin_switch()
  d$abort_switch()
  expect_equal(d$live(), BLUE)
  expect_error(d$abort_switch(), class = "deployment_error")
  expect_error(d$complete_switch(), class = "deployment_error")
})

test_that("unhealthy, crashing or empty targets are refused", {
  d <- BlueGreenDeployment$new("v1", svc("v1"))
  expect_error(d$begin_switch(), "nothing deployed", class = "deployment_error")
  d$deploy("v2", svc("v2", health = 503L))
  expect_error(d$switch_over(), "health check", class = "deployment_error")
  d$deploy("v3", function(request) stop("boom"))
  expect_error(d$switch_over(), class = "deployment_error")
  expect_equal(d$live(), BLUE)
})

test_that("a custom health path is used", {
  d <- BlueGreenDeployment$new("v1", svc("v1"), health_path = "/ready")
  d$deploy("v2", function(request) http_response(if (request$path == "/ready") 200L else 500L))
  expect_equal(d$switch_over(), GREEN)
})

test_that("rollback needs a target", {
  d <- BlueGreenDeployment$new("v1", svc("v1"))
  expect_error(d$rollback(), "nothing to roll back", class = "deployment_error")
})
