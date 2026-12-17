# Unit tests: Service Discovery (registry with TTL + round-robin client).
#
# Author: Animesh Kumar Dubey

#' A registry on a fake clock; set clock$now to move time.
new_registry <- function(ttl = 1000) {
  clock <- new.env()
  clock$now <- 0
  list(clock = clock, registry = ServiceRegistry$new(ttl, clock = function() clock$now))
}

ids_of <- function(instances) vapply(instances, function(i) i$instance_id, character(1))

test_that("healthy instances are sorted by instance id", {
  s <- new_registry()
  s$registry$register("orders", "o-2", "b")
  s$registry$register("orders", "o-1", "a")
  s$registry$register("users", "u-1", "c")
  expect_equal(ids_of(s$registry$healthy_instances("orders")), c("o-1", "o-2"))
})

test_that("an instance expires at exactly the ttl", {
  s <- new_registry()
  s$registry$register("orders", "o-1", "a")
  s$clock$now <- 999
  expect_length(s$registry$healthy_instances("orders"), 1)
  s$clock$now <- 1000
  expect_error(s$registry$healthy_instances("orders"), class = "no_healthy_instance_error")
})

test_that("a heartbeat extends the lease", {
  s <- new_registry()
  s$registry$register("orders", "o-1", "a")
  s$clock$now <- 900
  s$registry$heartbeat("orders", "o-1")
  s$clock$now <- 1899
  expect_equal(s$registry$healthy_instances("orders")[[1]]$last_heartbeat_ms, 900)
})

test_that("a late heartbeat is rejected and the instance must register again", {
  s <- new_registry(500)
  s$registry$register("users", "u-1", "a")
  s$clock$now <- 500
  expect_error(s$registry$heartbeat("users", "u-1"), class = "unknown_instance_error")
  expect_error(s$registry$healthy_instances("users"), class = "unknown_service_error")
  s$registry$register("users", "u-1", "z")
  expect_equal(s$registry$healthy_instances("users")[[1]]$address, "z")
})

test_that("a heartbeat for an unknown instance is an error", {
  s <- new_registry()
  expect_error(s$registry$heartbeat("users", "u-9"), class = "unknown_instance_error")
})

test_that("deregister is idempotent", {
  s <- new_registry()
  s$registry$register("users", "u-1", "a")
  expect_true(s$registry$deregister("users", "u-1"))
  expect_false(s$registry$deregister("users", "u-1"))
})

test_that("evict_expired counts the removed instances", {
  s <- new_registry(100)
  s$registry$register("a", "1", "x")
  s$registry$register("a", "2", "y")
  s$clock$now <- 50
  s$registry$register("b", "1", "z")
  s$clock$now <- 100
  expect_equal(s$registry$evict_expired(), 2)
  expect_equal(s$registry$evict_expired(), 0)
  expect_error(s$registry$healthy_instances("a"), class = "unknown_service_error")
})

test_that("blank arguments and a zero ttl are rejected", {
  expect_error(ServiceRegistry$new(0), class = "invalid_argument_error")
  s <- new_registry()
  expect_error(s$registry$register("", "1", "x"), class = "invalid_argument_error")
  expect_error(s$registry$register("a", " ", "x"), class = "invalid_argument_error")
  expect_error(s$registry$register("a", "1", ""), class = "invalid_argument_error")
})

test_that("round robin counters are kept per service", {
  s <- new_registry()
  for (svc in c("a", "b")) for (i in 1:2) s$registry$register(svc, as.character(i), paste0(svc, i))
  client <- DiscoveryClient$new(s$registry)
  picks <- vapply(c("a", "b", "a", "b", "a"), function(svc) client$next_instance(svc)$address, character(1))
  expect_equal(unname(picks), c("a1", "b1", "a2", "b2", "a1"))
})

test_that("a failed lookup does not move the round robin counter", {
  s <- new_registry(100)
  s$registry$register("a", "1", "x")
  s$registry$register("a", "2", "y")
  client <- DiscoveryClient$new(s$registry)
  expect_equal(client$next_instance("a")$address, "x")
  s$clock$now <- 100
  expect_error(client$next_instance("a"), class = "no_healthy_instance_error")
  s$registry$register("a", "1", "x")
  s$registry$register("a", "2", "y")
  expect_equal(client$next_instance("a")$address, "y")
})

test_that("an unknown service is an error for the client", {
  s <- new_registry()
  expect_error(DiscoveryClient$new(s$registry)$next_instance("payments"), class = "unknown_service_error")
})
