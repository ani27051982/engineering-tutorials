# Regression: fixtures/regression/ratelimiter.json.
# Every op carries the clock time first: set the clock, then call.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("ratelimiter")

for (case in fx$cases) {
  test_that(sprintf("rate limiter fixture: %s", case$name), {
    now <- 0
    limiter <- RateLimiter$new(case$args$capacity, case$args$refill_per_second, clock = function() now)
    for (i in seq_along(case$ops)) {
      op <- case$ops[[i]]
      now <- op[[2]]
      got <- tryCatch(
        switch(op[[1]],
          try_acquire = limiter$try_acquire(op[[3]]),
          set_override = limiter$set_override(op[[3]], op[[4]], op[[5]])
        ),
        error = function(e) "error"
      )
      expect_equal(got, case$expected[[i]], info = sprintf("op %d", i))
    }
  })
}
