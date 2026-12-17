# Integration: one release of the orders service through all five deployment
# patterns.
#
#   1. Strangler fig: the monolith answers everything; /orders is first
#      shadowed (no mismatches), then migrated to the new orders service.
#   2. Sidecar: the new service is reached only through its sidecar, which
#      adds the token and request ids, retries GETs once and keeps metrics.
#   3. Blue/green: orders v1 runs on blue.
#   4. Feature flags: v2 ships "express shipping" dark behind a flag.
#   5. Canary: a broken v2.0 is rolled back automatically by its first error
#      (the sidecar's retry then lands on stable, so the user never sees it);
#      the fixed v2.1 is promoted 1 -> 5 -> 25 -> 50 -> 100 %.
#   6. Blue/green cut-over: v2.1 goes to green, the canary is retired, the
#      flag is opened, killed, and finally blue/green rolls back to v1.
#
# Author: Animesh Kumar Dubey

USERS <- sprintf("user-%d", 1:40)

monolith <- function(request) http_response(200L, paste("order page", request$path))

#' A version of the new orders service; it knows nothing about tokens,
#' retries or metrics (the sidecar's job).
orders_service <- function(version, flags = NULL, broken = FALSE) {
  force(version)
  function(request) {
    if (request$path == "/health") return(http_response(200L, "ok"))
    stopifnot(identical(request$headers$authorization, "Bearer orders-token")) # added by the sidecar
    if (broken) return(http_response(500L, paste(version, "crashed")))
    body <- paste("order page", request$path)
    user <- request$headers[["x-user-id"]]
    if (!is.null(flags) && flags$is_enabled("express-shipping", EvaluationContext(user))) {
      body <- paste(body, "+express")
    }
    http_response(200L, body)
  }
}

get <- function(router, user, path = "/orders/42") {
  router$handle(list(method = "GET", path = path, headers = list(`x-user-id` = user)))
}

test_that("a release goes through strangler, flag, canary and blue/green behind a sidecar", {
  flags <- FeatureFlags$new()
  flags$define(FlagDefinition("express-shipping", allowlist = "user-1"))
  deployment <- BlueGreenDeployment$new("v1", orders_service("v1"))

  # What the sidecar fronts can be swapped (blue/green, then canary, then
  # blue/green again) without the sidecar or the router noticing.
  entry <- deployment$handle
  sidecar <- Sidecar$new(function(request) entry(request), SidecarConfig("orders-token", TRUE))
  router <- StranglerRouter$new(monolith, sidecar$handle)
  via_canary <- function(release) {
    function(request) release$serve(request$headers[["x-user-id"]], request)
  }
  modern_requests <- 0

  # 1. Strangle /orders in: shadow first, then migrate.
  router$shadow("/orders")
  expect_equal(get(router, "user-5")$body, "order page /orders/42")
  modern_requests <- modern_requests + 1
  expect_equal(router$mismatches(), character())
  router$migrate("/orders")
  expect_equal(c(router$route("/orders/42"), router$route("/users/1")), c(MODERN, LEGACY))

  # 2. A broken v2.0 as a canary: the first canary error rolls it back.
  broken <- CanaryRelease$new(deployment$handle, orders_service("v2.0", flags, broken = TRUE), 100)
  entry <- via_canary(broken)
  expect_equal(broken$promote(), 1L)
  canary_user <- Find(function(u) broken$route(u) == CANARY, USERS)
  response <- get(router, canary_user)
  modern_requests <- modern_requests + 1
  # The sidecar retried the GET; by then the canary had rolled itself back.
  expect_equal(response$status, 200L)
  expect_equal(broken$state(), "ROLLED_BACK")
  expect_equal(c(broken$metrics(CANARY)$errors, broken$metrics(STABLE)$requests), c(1, 1))

  # 3. The fixed v2.1 goes through every stage with healthy traffic.
  canary <- CanaryRelease$new(deployment$handle, orders_service("v2.1", flags), 100, min_requests = 5)
  entry <- via_canary(canary)
  seen_express <- character()
  stages <- integer()
  while (canary$state() != "COMPLETE") {
    stages <- c(stages, canary$promote())
    for (user in USERS) {
      response <- get(router, user)
      modern_requests <- modern_requests + 1
      expect_equal(response$status, 200L)
      if (endsWith(response$body, "+express")) seen_express <- union(seen_express, user)
    }
  }
  expect_equal(stages, CANARY_STAGES)
  expect_equal(seen_express, "user-1") # shipped dark: only the allowlisted tester sees it
  expect_equal(canary$metrics(CANARY)$errors, 0)

  # 4. Blue/green cut-over to v2.1 and retire the canary.
  expect_equal(deployment$deploy("v2.1", orders_service("v2.1", flags)), GREEN)
  expect_equal(deployment$switch_over(), GREEN)
  entry <- deployment$handle
  flags$set_rollout("express-shipping", 100)
  expect_true(endsWith(get(router, "user-7")$body, "+express"))
  flags$kill("express-shipping")
  expect_false(endsWith(get(router, "user-1")$body, "+express"))
  modern_requests <- modern_requests + 2

  # 5. Instant rollback to v1 on blue.
  deployment$rollback()
  flags$enable("express-shipping")
  expect_equal(get(router, "user-1")$body, "order page /orders/42")
  modern_requests <- modern_requests + 1

  # The sidecar saw every request to the new service and no error survived.
  expect_equal(sidecar$metrics(), list(list(route = "GET /orders/42", count = modern_requests, errors = 0)))
  expect_equal(get(router, "user-1", "/users/1")$body, "order page /users/1") # never migrated
  expect_equal(sidecar$metrics()[[1]]$count, modern_requests)
})
