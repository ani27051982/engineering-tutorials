# Regression: fixtures/regression/servicediscovery.json.
# One registry and one client per case on a fake clock that starts at 0.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("servicediscovery")

#' Run one op; any error becomes the fixture's "error" marker.
run_discovery_op <- function(registry, client, clock, op) {
  tryCatch(switch(op[[1]],
    advance = { clock$now <- clock$now + op[[2]]; NULL },
    register = registry$register(op[[2]], op[[3]], op[[4]]),
    heartbeat = registry$heartbeat(op[[2]], op[[3]]),
    deregister = registry$deregister(op[[2]], op[[3]]),
    evict_expired = registry$evict_expired(),
    healthy_instances = lapply(registry$healthy_instances(op[[2]]), function(i) i$instance_id),
    next_instance = client$next_instance(op[[2]])$address,
    stop("unknown op ", op[[1]])
  ), error = function(e) "error")
}

for (case in fx$cases) {
  test_that(sprintf("service discovery fixture: %s", case$name), {
    clock <- new.env()
    clock$now <- 0
    registry <- ServiceRegistry$new(case$ttl_ms, clock = function() clock$now)
    client <- DiscoveryClient$new(registry)
    for (i in seq_along(case$ops)) {
      got <- run_discovery_op(registry, client, clock, case$ops[[i]])
      expect_equal(got, case$expected[[i]], info = sprintf("op %d", i))
    }
  })
}
