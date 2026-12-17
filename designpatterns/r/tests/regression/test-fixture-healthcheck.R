# Regression: fixtures/regression/healthcheck.json.
# Components get scripted checks ("UP", "DOWN" or "THROW"); "runs" counts how
# often a component's check really ran (the TTL cache skips runs).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("healthcheck")

for (case in fx$cases) {
  test_that(sprintf("health check fixture: %s", case$name), {
    now <- 0
    live <- TRUE
    scripted <- list()
    runs <- list()
    health <- HealthChecker$new(clock = function() now, ttl_ms = case$ttl_ms,
                                liveness_probe = function() if (live) check_up() else check_down("process broken"))
    make_check <- function(name) {
      force(name)
      function() {
        runs[[name]] <<- runs[[name]] + 1L
        switch(scripted[[name]],
          UP = check_up("ok"),
          DOWN = check_down("scripted down"),
          THROW = stop("check crashed")
        )
      }
    }
    for (component in case$components) {
      scripted[[component[[1]]]] <- "UP"
      runs[[component[[1]]]] <- 0L
      health$register(component[[1]], component[[2]], make_check(component[[1]]))
    }
    for (i in seq_along(case$ops)) {
      op <- case$ops[[i]]
      info <- sprintf("op %d (%s)", i, op[[1]])
      want <- case$expected[[i]]
      switch(op[[1]],
        set = {
          scripted[[op[[2]]]] <- op[[3]]
          expect_null(want, info = info)
        },
        set_live = {
          live <- op[[2]]
          expect_null(want, info = info)
        },
        runs = expect_equal(runs[[op[[2]]]], want, info = info),
        liveness = {
          now <- op[[2]]
          report <- health$liveness()
          expect_equal(list(status = report$status, http_status = report$http_status), want, info = info)
        },
        readiness = {
          now <- op[[2]]
          report <- health$readiness()
          expect_equal(report$status, want$status, info = info)
          expect_equal(report$http_status, want$http_status, info = info)
          # unlist() turns both an empty report and `{}` into NULL.
          got_components <- unlist(lapply(report$components, function(c) c$status))
          expect_equal(got_components, unlist(want$components), info = info)
        }
      )
    }
  })
}
