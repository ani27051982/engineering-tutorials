# Regression: the five deployment fixtures (sidecar, stranglerfig, bluegreen,
# canary, featureflags). Each case replays its ops and compares the whole
# result list with `expected` at once. A JSON null is an R NULL inside a
# list, which lapply() keeps (assigning NULL with [[<- would delete it).
#
# Author: Animesh Kumar Dubey

#' Run `expr`; a condition of class `cls` becomes the fixture marker "error".
or_error <- function(expr, cls) {
  tryCatch(expr, error = function(e) if (inherits(e, cls)) "error" else stop(e))
}

#' A list of JSON strings as a character vector.
chr <- function(x) as.character(unlist(x))

for (case in load_fixture("sidecar")$cases) {
  test_that(sprintf("sidecar fixture: %s", case$name), {
    # The fake app answers the step's statuses in order (repeating the last,
    # 200 for none) and records what it saw on each call.
    state <- new.env()
    app <- function(request) {
      state$seen <- c(state$seen, list(list(
        auth = if (is.null(request$headers[["authorization"]])) "" else request$headers[["authorization"]],
        id = request$headers[["x-request-id"]])))
      n <- length(state$seen)
      statuses <- state$statuses
      status <- if (length(statuses) == 0) 200L else statuses[[min(n, length(statuses))]]
      http_response(status, paste(request$method, request$path))
    }
    cfg <- function(x) SidecarConfig(x$auth_token, x$retry_idempotent)
    s <- Sidecar$new(app, cfg(case$config))
    results <- lapply(case$steps, function(step) {
      if (step$op == "reconfigure") {
        s$reconfigure(cfg(step))
        return(NULL)
      }
      state$statuses <- unlist(step$app_statuses)
      state$seen <- list()
      headers <- if (nzchar(step$request_id)) list(`x-request-id` = step$request_id) else list()
      res <- s$handle(list(method = step$method, path = step$path, headers = headers))
      last <- state$seen[[length(state$seen)]]
      expect_equal(res$headers[["x-request-id"]], last$id)
      list(status = res$status, attempts = length(state$seen), request_id = last$id, auth_seen = last$auth)
    })
    actual <- list(results = results, log = as.list(s$log()), metrics = s$metrics())
    expect_equal(actual, case$expected)
  })
}

for (case in load_fixture("stranglerfig")$cases) {
  test_that(sprintf("strangler fig fixture: %s", case$name), {
    differs <- chr(case$modern_differs)
    fails <- chr(case$modern_fails)
    calls <- 0L
    modern <- function(request) {
      calls <<- calls + 1L
      if (request$path %in% fails) http_response(500L, "boom")
      else if (request$path %in% differs) http_response(200L, paste0("ok:", request$path, ":v2"))
      else http_response(200L, paste0("ok:", request$path))
    }
    r <- StranglerRouter$new(function(request) http_response(200L, paste0("ok:", request$path)), modern)
    actual <- lapply(case$ops, function(op) {
      switch(op[[1]],
        shadow = or_error({ r$shadow(op[[2]]); NULL }, "strangler_error"),
        migrate = or_error({ r$migrate(op[[2]]); NULL }, "strangler_error"),
        rollback = or_error({ r$rollback(op[[2]]); NULL }, "strangler_error"),
        route = r$route(op[[2]]),
        handle = {
          res <- r$handle(list(method = op[[2]], path = op[[3]]))
          paste0(res$status, ":", res$body)
        },
        mismatches = as.list(r$mismatches()),
        routes = as.list(r$routes()),
        modern_calls = calls,
        stop("unknown op ", op[[1]]))
    })
    expect_equal(actual, case$expected)
  })
}

for (case in load_fixture("bluegreen")$cases) {
  test_that(sprintf("blue/green fixture: %s", case$name), {
    unhealthy <- chr(case$unhealthy)
    handler_for <- function(version) {
      force(version)
      function(request) {
        if (request$path == "/health") {
          http_response(if (version %in% unhealthy) 503L else 200L, "health")
        } else {
          http_response(200L, version)
        }
      }
    }
    d <- BlueGreenDeployment$new(case$initial_version, handler_for(case$initial_version))
    actual <- lapply(case$ops, function(op) {
      switch(op[[1]],
        deploy = or_error(d$deploy(op[[2]], handler_for(op[[2]])), "deployment_error"),
        begin_switch = or_error(d$begin_switch(), "deployment_error"),
        complete_switch = or_error(d$complete_switch(), "deployment_error"),
        switch_over = or_error(d$switch_over(), "deployment_error"),
        rollback = or_error(d$rollback(), "deployment_error"),
        abort_switch = or_error(d$abort_switch(), "deployment_error"),
        live = d$live(),
        version = or_error(d$version_of(op[[2]]), "deployment_error"),
        is_switching = d$is_switching(),
        serve = d$handle(list(method = "GET", path = op[[2]]))$body,
        stop("unknown op ", op[[1]]))
    })
    expect_equal(actual, case$expected)
  })
}

canary_fx <- load_fixture("canary")

test_that("canary fixture: stages and known hash values", {
  expect_equal(as.list(CANARY_STAGES), canary_fx$stages)
  for (h in canary_fx$hashes) {
    expect_equal(fnv1a32(h$key), h$fnv1a32, info = h$key)
    expect_equal(stable_bucket(h$key), h$bucket, info = h$key)
  }
})

for (case in canary_fx$cases) {
  test_that(sprintf("canary fixture: %s", case$name), {
    r <- CanaryRelease$new(function(request) http_response(200L, "stable"),
                           function(request) http_response(case$canary_status, "canary"),
                           case$config$threshold_per_mille, case$config$min_requests)
    pair <- function(m) list(m$requests, m$errors)
    actual <- lapply(case$ops, function(op) {
      switch(op[[1]],
        promote = or_error(r$promote(), "canary_error"),
        rollback = or_error(r$rollback(), "canary_error"),
        record = or_error(r$record(op[[2]], op[[3]]), "canary_error"),
        percent = r$percent(),
        state = r$state(),
        route = r$route(op[[2]]),
        bucket = stable_bucket(op[[2]]),
        serve = {
          res <- r$serve(op[[2]], list(method = "GET", path = "/"))
          paste0(res$body, ":", res$status)
        },
        metrics = or_error(pair(r$metrics(op[[2]])), "canary_error"),
        stage_metrics = pair(r$stage_metrics()),
        stop("unknown op ", op[[1]]))
    })
    expect_equal(actual, case$expected)
  })
}

flags_fx <- load_fixture("featureflags")

#' A fixture definition as a FlagDefinition().
definition <- function(f) {
  FlagDefinition(f$name, f$enabled, f$default_value, f$allowlist, f$denylist,
                 lapply(f$rules, function(r) AttributeRule(r$attribute, r$equals, r$value)),
                 f$rollout_percent)
}

test_that("feature flags fixture: reasons and known buckets", {
  expect_setequal(unlist(Reason), unlist(flags_fx$reasons))
  for (b in flags_fx$buckets) {
    expect_equal(b$key, paste0(b$flag, ":", b$user))
    expect_equal(fnv1a32(b$key), b$fnv1a32, info = b$key)
    expect_equal(stable_bucket(b$key), b$bucket, info = b$key)
  }
})

for (case in flags_fx$cases) {
  test_that(sprintf("feature flags fixture: %s", case$name), {
    flags <- FeatureFlags$new()
    for (f in case$flags) flags$define(definition(f))
    actual <- lapply(case$ops, function(op) {
      switch(op[[1]],
        evaluate = flags$evaluate(op[[2]], EvaluationContext(op[[3]], op[[4]]), op[[5]]),
        kill = or_error({ flags$kill(op[[2]]); NULL }, "flag_error"),
        enable = or_error({ flags$enable(op[[2]]); NULL }, "flag_error"),
        set_rollout = or_error({ flags$set_rollout(op[[2]], op[[3]]); NULL }, "flag_error"),
        define = or_error({ flags$define(definition(op[[2]])); NULL }, "flag_error"),
        stop("unknown op ", op[[1]]))
    })
    expect_equal(actual, case$expected)
  })
}
