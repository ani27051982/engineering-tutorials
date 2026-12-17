# Unit tests: algorithms/greedy/jobsequencing (job_sequencing)
#
# Author: Animesh Kumar Dubey

test_that("job_sequencing schedules by profit into the latest free slot", {
  jobs <- list(list("a", 2, 100), list("b", 1, 19), list("c", 2, 27), list("d", 1, 25), list("e", 3, 15))
  expect_identical(job_sequencing(jobs), list(profit = 142, count = 3, schedule = c("c", "a", "e")))
  jobs <- list(list("a", 4, 20), list("b", 1, 10), list("c", 1, 40), list("d", 1, 30))
  expect_identical(job_sequencing(jobs)$schedule, c("c", "a"))
})

test_that("job_sequencing keeps input order on equal profits and schedules zero-profit jobs", {
  expect_identical(job_sequencing(list(list("a", 2, 10), list("b", 2, 10), list("c", 2, 10)))$schedule,
                   c("b", "a"))
  expect_identical(job_sequencing(list(list("a", 1, 0), list("b", 2, 5))),
                   list(profit = 5, count = 2, schedule = c("a", "b")))
})

test_that("job_sequencing returns an empty schedule for no jobs", {
  expect_identical(job_sequencing(list()), list(profit = 0, count = 0, schedule = character(0)))
})

test_that("job_sequencing rejects deadlines below 1, negative profits and bad jobs", {
  expect_error(job_sequencing(list(list("a", 0, 5))), class = "tutorial_value_error")
  expect_error(job_sequencing(list(list("a", 1, -5))), class = "tutorial_value_error")
  expect_error(job_sequencing(list(list("a", 1))), class = "tutorial_value_error")
  expect_error(job_sequencing("a"), class = "tutorial_value_error")
})
