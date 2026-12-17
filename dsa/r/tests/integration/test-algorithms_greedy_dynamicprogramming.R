# Integration: the greedy lessons checked against dynamic programming and
# brute force: a fractional knapsack is never worse than the 0/1 knapsack,
# and activity selection and job sequencing reach the brute-force optimum.
#
# Author: Animesh Kumar Dubey

test_that("fractional_knapsack >= knapsack and equal when everything fits", {
  set.seed(55)
  for (trial in 1:40) {
    n <- sample(0:8, 1)
    w <- sample(1:10, n, replace = TRUE)
    v <- sample(0:20, n, replace = TRUE)
    cap <- sample(0:30, 1)
    frac <- fractional_knapsack(w, v, cap)
    whole <- knapsack(w, v, cap)
    expect_gte(frac + 1e-9, whole)
    if (sum(w) <= cap) expect_equal(frac, whole)
  }
})

test_that("activity_selection picks as many activities as brute force", {
  set.seed(66)
  for (trial in 1:40) {
    n <- sample(0:9, 1)
    starts <- sample(0:12, n, replace = TRUE)
    acts <- lapply(seq_len(n), function(i) c(starts[i], starts[i] + sample(0:4, 1)))
    best <- 0
    for (mask in seq_len(2^n) - 1) {
      chosen <- acts[bitwAnd(mask, 2^(seq_len(n) - 1)) != 0]
      if (length(chosen) <= best) next
      # Compatible iff, ordered by (finish, start), each starts after the previous finishes.
      ord <- order(vapply(chosen, `[`, numeric(1), 2), vapply(chosen, `[`, numeric(1), 1))
      ends <- vapply(chosen[ord], `[`, numeric(1), 2)
      begins <- vapply(chosen[ord], `[`, numeric(1), 1)
      if (length(chosen) < 2 || all(begins[-1] >= ends[-length(ends)])) best <- length(chosen)
    }
    expect_length(activity_selection(acts), best)
  }
})

test_that("job_sequencing earns the brute-force maximum profit", {
  set.seed(77)
  for (trial in 1:30) {
    n <- sample(0:7, 1)
    deadlines <- sample(1:4, n, replace = TRUE)
    profits <- sample(0:30, n, replace = TRUE)
    jobs <- lapply(seq_len(n), function(i) list(letters[i], deadlines[i], profits[i]))
    best <- 0
    for (mask in seq_len(2^n) - 1) {
      pick <- bitwAnd(mask, 2^(seq_len(n) - 1)) != 0
      d <- sort(deadlines[pick])
      # Feasible iff the i-th earliest deadline is at least i (EDF schedule).
      if (all(d >= seq_along(d))) best <- max(best, sum(profits[pick]))
    }
    expect_identical(job_sequencing(jobs)$profit, as.numeric(best))
  }
})
