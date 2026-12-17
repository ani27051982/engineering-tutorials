# Integration: rate limiter -> bulkhead -> timeout -> fallback on one request
# path, with a health check that reports a saturated bulkhead.
#
# A product page endpoint:
#   1. the rate limiter turns away a client over its limit with 429 and a
#      Retry-After-Ms header, before any work is done;
#   2. the catalog call runs in the "catalog" bulkhead (two slots);
#   3. it runs under the request deadline (1000 ms) with a 300 ms per-call timeout;
#   4. a bulkhead rejection or a timeout is served by the fallback chain: the
#      last good page for that product, else a generic page.
# The health check reports the saturated bulkhead as a non-critical DOWN
# component, so readiness is DEGRADED (still 200) while the pool is full.
#
# Author: Animesh Kumar Dubey

REQUEST_BUDGET_MS <- 1000
CATALOG_TIMEOUT_MS <- 300

#' Build the composed endpoint; everything shares one ManualClock.
product_endpoint <- function() {
  clock <- ManualClock$new()
  backend <- new.env()
  backend$latency_ms <- 50
  backend$calls <- 0
  limiter <- RateLimiter$new(3, 1, clock = clock$now)
  bulkheads <- BulkheadRegistry$new()
  catalog <- bulkheads$register("catalog", 2, 0)
  deadline <- NULL

  catalog_page <- function(product) {
    function(timeout_ms) {
      backend$calls <- backend$calls + 1
      SimulatedDownstream$new(clock, backend$latency_ms, paste0("page:", product))$call(timeout_ms)
    }
  }
  primary <- function(product) {
    catalog$execute(function() deadline$call(catalog_page(product), timeout_ms = CATALOG_TIMEOUT_MS))
  }
  pages <- FallbackChain$new(primary, function() "page:generic")

  health <- HealthChecker$new(clock$now, ttl_ms = 0)
  health$register("catalog-bulkhead", FALSE, function() {
    detail <- sprintf("%d/%d active", catalog$active_count(), catalog$max_concurrent)
    if (catalog$is_saturated()) check_down(paste("saturated:", detail)) else check_up(detail)
  })

  handle <- function(api_key, product) {
    decision <- limiter$try_acquire(api_key)
    if (!decision$allowed) {
      return(http_response(429, "rate limited", list(`Retry-After-Ms` = as.character(decision$retry_after_ms))))
    }
    deadline <<- Deadline$new(clock$now, REQUEST_BUDGET_MS)
    result <- tryCatch(pages$get(product), no_fallback_left_error = function(e) NULL)
    if (is.null(result)) return(http_response(503, "unavailable"))
    http_response(200, result$value, list(`X-Source` = result$source))
  }
  list(clock = clock, backend = backend, catalog = catalog, health = health, handle = handle)
}

test_that("a healthy path serves the primary and gives the slot back", {
  e <- product_endpoint()
  r <- e$handle("key-a", "sku-1")
  expect_equal(list(r$status, r$body, r$headers$`X-Source`), list(200L, "page:sku-1", "primary"))
  expect_equal(e$catalog$active_count(), 0)
  expect_equal(e$health$readiness()$status, "UP")
})

test_that("a slow catalog times out and the last good page is served", {
  e <- product_endpoint()
  e$handle("key-a", "sku-1")
  e$backend$latency_ms <- 5000
  started <- e$clock$now()
  r <- e$handle("key-a", "sku-1")
  expect_equal(list(r$body, r$headers$`X-Source`), list("page:sku-1", "cache"))
  expect_equal(e$clock$now() - started, CATALOG_TIMEOUT_MS) # waited only for the timeout
  expect_equal(e$handle("key-a", "sku-2")$headers$`X-Source`, "default")
})

test_that("a saturated bulkhead degrades readiness and the fallback answers", {
  e <- product_endpoint()
  e$handle("key-a", "sku-1")
  # Two slow catalog calls from other requests are still in flight.
  e$catalog$acquire("in-flight-1")
  e$catalog$acquire("in-flight-2")
  report <- e$health$readiness()
  expect_equal(list(report$status, report$http_status), list("DEGRADED", 200L))
  expect_equal(report$components[["catalog-bulkhead"]]$details, "saturated: 2/2 active")

  calls_before <- e$backend$calls
  r <- e$handle("key-a", "sku-1")
  expect_equal(list(r$status, r$headers$`X-Source`), list(200L, "cache"))
  expect_equal(e$backend$calls, calls_before) # rejected before reaching the backend
  expect_equal(e$catalog$rejected_count(), 1)

  e$catalog$release("in-flight-1")
  expect_equal(e$health$readiness()$status, "UP")
  expect_equal(e$handle("key-a", "sku-1")$headers$`X-Source`, "primary")
})

test_that("a rate-limited client gets 429 and never reaches the bulkhead", {
  e <- product_endpoint()
  for (i in 1:3) expect_equal(e$handle("key-a", "sku-1")$status, 200L)
  calls_before <- e$backend$calls
  e$clock$advance(1)
  r <- e$handle("key-a", "sku-1")
  expect_equal(r$status, 429L)
  # Three 50 ms backend calls plus 1 ms refilled 151 of the 1000 milli-tokens needed.
  expect_equal(r$headers$`Retry-After-Ms`, "849")
  expect_equal(e$backend$calls, calls_before)
  expect_equal(e$handle("key-b", "sku-1")$status, 200L) # another client is unaffected
})
