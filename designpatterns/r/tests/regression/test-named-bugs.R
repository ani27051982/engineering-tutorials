# Named regressions: each test guards a bug that is easy to reintroduce.
# The test name says which bug.
#
# Author: Animesh Kumar Dubey

test_that("bug: strategy built in a loop must capture its own parameter (lazy promise)", {
  # If percentage_pricing() did not evaluate `percent` before returning the
  # closure, every strategy below would use the loop's final value.
  strategies <- list()
  for (p in c(10, 20, 30)) strategies[[length(strategies) + 1]] <- percentage_pricing(p)
  expect_equal(vapply(strategies, function(s) s(1000, 1), numeric(1)), c(900, 800, 700))
})

test_that("bug: percentage pricing must not overflow 32-bit integers", {
  # 2e9 cents * 3 exceeds .Machine$integer.max; integer maths would give NA.
  expect_equal(percentage_pricing(10)(2000000000L, 3L), 5.4e9)
  expect_equal(regular_pricing()(.Machine$integer.max, 2L), 2 * .Machine$integer.max)
})

test_that("bug: percentage rounding must be half-up, not R's banker's round()", {
  expect_equal(percentage_pricing(50)(1, 1), 1)   # 0.5 -> 1 (round(0.5) == 0)
  expect_equal(percentage_pricing(50)(5, 1), 3)   # 2.5 -> 3 (round(2.5) == 2)
})

test_that("bug: Document$copy must deep-copy sections stored in a list", {
  # R6's clone(deep = TRUE) does not descend into plain lists of R6 objects;
  # without the private deep_clone() the sections would be shared.
  doc <- Document$new("d", list(Section$new("s", "p")))
  shallow <- doc$clone()
  shallow$sections[[1]]$add_paragraph("leak")
  expect_equal(doc$sections[[1]]$paragraphs, c("p", "leak")) # the bug, demonstrated
  deep <- doc$copy()
  deep$sections[[1]]$add_paragraph("isolated")
  expect_equal(doc$sections[[1]]$paragraphs, c("p", "leak"))
})

test_that("bug: R6 instances must not share a mutable environment field", {
  # An env used as a field DEFAULT is created once and shared by every
  # instance; caches and metadata must be created in initialize().
  a <- CachingProxy$new(SlowDataService$new(list(k = "A")))
  b <- CachingProxy$new(SlowDataService$new(list(k = "B")))
  a$fetch("k")
  expect_equal(b$fetch("k"), "B")
  d1 <- Document$new("1")
  d2 <- Document$new("2")
  d1$metadata$x <- 1
  expect_null(d2$metadata$x)
})

test_that("bug: api gateway prefix must respect path-segment boundaries", {
  expect_equal(match_route(list(c("/users", "u")), "/usersx"), "404")
  expect_equal(match_route(list(c("/users", "u")), "/users-admin"), "404")
})

test_that("bug: circuit breaker half-open failure re-opens with a FRESH timeout", {
  now <- 0
  cb <- CircuitBreaker$new(1, 100, clock = function() now)
  try(cb$call(function() stop("x")), silent = TRUE) # opened at 0
  now <- 150
  try(cb$call(function() stop("x")), silent = TRUE) # trial fails, re-opened at 150
  now <- 200 # 200 ms after the FIRST opening but only 50 after the second
  expect_error(cb$call(function() "ok"), class = "circuit_open_error")
})

test_that("bug: retry must not sleep after the final attempt", {
  slept <- numeric()
  try(with_retry(retry_policy(2, 100, 2, 1000), function() stop("x"),
                 sleep = function(ms) slept <<- c(slept, ms)), silent = TRUE)
  expect_equal(slept, 100)
})

test_that("bug: retry delay stays capped even when multiplier^n overflows", {
  p <- retry_policy(max_attempts = 3, base_delay_ms = 1, multiplier = 10, max_delay_ms = 500)
  expect_equal(backoff_delay_ms(p, 5000), 500) # 10^4999 is Inf
})

test_that("bug: outbox relay must stop at the first failure to keep order", {
  store <- OutboxStore$new()
  for (o in c("o1", "o2", "o3")) store$save_order_with_event(o, list())
  seen <- character()
  relay <- OutboxRelay$new(store, function(e) {
    if (e$id == "evt-2") stop("broker hiccup")
    seen <<- c(seen, e$id)
  })
  relay$run_once()
  expect_equal(seen, "evt-1") # evt-3 must NOT overtake evt-2
  expect_equal(vapply(store$pending_events(), function(e) e$id, ""), c("evt-2", "evt-3"))
})

test_that("bug: unsubscribe during publish must not skip the next subscriber", {
  bus <- EventBus$new()
  got <- character()
  bus$subscribe("a", "t", function(m, t) {
    got <<- c(got, "a")
    bus$unsubscribe("a", "t")
  })
  bus$subscribe("b", "t", function(m, t) got <<- c(got, "b"))
  bus$publish("t", "m")
  expect_equal(got, c("a", "b"))
  expect_equal(bus$subscribers("t"), "b")
})

test_that("bug: invalid state transition must leave the state unchanged", {
  o <- Order$new()
  o$pay()
  try(o$deliver(), silent = TRUE)
  expect_equal(o$state(), "PAID")
  expect_equal(o$history(), c("NEW", "PAID"))
})

test_that("bug: command delete undo restores only what was actually removed", {
  editor <- TextEditor$new()
  history <- CommandHistory$new()
  history$execute(AppendCommand$new(editor, "ab"))
  history$execute(DeleteCommand$new(editor, 5)) # only 2 chars exist
  history$undo()
  expect_equal(editor$text, "ab")
})

test_that("bug: the gateway added a second x-request-id next to the client's instead of keeping it", {
  seen <- NULL
  gw <- ApiGateway$new()
  gw$add_route("/", "any")
  gw$register_service("any", function(request) {
    seen <<- request$headers
    http_response(200L, "ok")
  })
  response <- gw$handle(list(path = "/", headers = list(`X-Request-Id` = "trace-1", accept = "text/plain")))
  expect_equal(seen, list(accept = "text/plain", `x-request-id` = "trace-1"))
  expect_equal(response$headers[["x-request-id"]], "trace-1")
  expect_equal(gw$handle(list(path = "/", headers = list(`x-request-id` = "")))$headers[["x-request-id"]], "req-1")
})

test_that("bug: names were sorted by the locale, so the order differed between machines", {
  # A plain sort() puts "alpha" before "Beta" in most locales and after it in "C",
  # which testthat sets. Use the first other locale that this machine has.
  old <- Sys.getlocale("LC_COLLATE")
  on.exit(Sys.setlocale("LC_COLLATE", old))
  for (locale in c("en_US.UTF-8", "C.UTF-8")) {
    if (nzchar(suppressWarnings(Sys.setlocale("LC_COLLATE", locale)))) break
  }
  registry <- PrototypeRegistry$new()
  expect_length(registry$names(), 0) # sort(NULL, method = "radix") would be an error
  for (name in c("alpha", "Beta")) registry$register(name, Document$new(name))
  expect_equal(registry$names(), c("Beta", "alpha"))
  reset_app_config_for_tests()
  config <- get_app_config()
  config$set("Zone", "eu")
  expect_equal(config$keys(), c("Zone", "app_name", "log_level", "max_connections"))
  reset_app_config_for_tests()
  factory <- NotificationFactory$new()
  factory$register("e_fax", function() EmailNotifier$new())
  expect_equal(factory$channels(), c("e_fax", "email", "push", "sms"))
})

test_that("bug: the gateway sent the error text of a failed service, host names and all, to the client", {
  gw <- ApiGateway$new()
  gw$add_route("/", "orders")
  gw$register_service("orders", function(request) stop("cannot reach orders-db.internal:5432"))
  response <- gw$handle(list(path = "/"))
  expect_equal(response$status, 502L)
  expect_equal(response$body, "service orders unavailable")
})

test_that("bug: a service that answered with its own request id gave the response two ids", {
  gw <- ApiGateway$new()
  gw$add_route("/", "any")
  gw$register_service("any", function(request) http_response(200L, "ok", list(`X-Request-Id` = "other")))
  expect_equal(gw$handle(list(path = "/"))$headers, list(`x-request-id` = "req-1"))
})
