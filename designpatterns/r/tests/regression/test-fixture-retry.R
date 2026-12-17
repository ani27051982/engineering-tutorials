# Regression: fixtures/regression/retry.json (delays recorded by the sleeper).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("retry")

for (case in fx$cases) {
  test_that(sprintf("retry fixture: %s", case$name), {
    cfg <- case$config
    policy <- retry_policy(cfg$max_attempts, cfg$base_delay_ms, cfg$multiplier, cfg$max_delay_ms)
    attempts <- 0
    delays <- numeric()
    fn <- function() {
      attempts <<- attempts + 1
      # Outcomes beyond the scripted list count as failures (as in the reference).
      if (attempts <= length(case$outcomes) && case$outcomes[[attempts]] == "ok") "ok" else stop("fail")
    }
    result <- tryCatch(with_retry(policy, fn, sleep = function(ms) delays <<- c(delays, ms)),
                       retry_exhausted_error = function(e) "error")
    expect_equal(result, case$expected$result)
    expect_equal(attempts, case$expected$attempts)
    expect_equal(delays, as.numeric(unlist(case$expected$delays_ms)))
  })
}
