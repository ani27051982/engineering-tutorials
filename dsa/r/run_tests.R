#!/usr/bin/env Rscript
# run_tests.R
#
# Runs one test suite of the R DSA tutorial and exits non-zero on failure.
#
#   Rscript run_tests.R unit          # tests/unit
#   Rscript run_tests.R integration   # tests/integration
#   Rscript run_tests.R regression    # tests/regression
#   Rscript run_tests.R all           # all three, in that order
#
# Why a custom runner instead of `testthat::test_dir()` alone? This folder is
# a collection of lessons, not an R package, so there is no package to load.
# We source load_all.R and tests/helpers.R into the global environment (each
# test file runs in a child of it), then turn testthat's results into a
# process exit status that make and CI understand.
#
# Author: Animesh Kumar Dubey

suppressPackageStartupMessages({
  library(testthat)
  library(jsonlite)
  library(R6)
})

args <- commandArgs(trailingOnly = TRUE)
suite <- if (length(args) == 0) "all" else args[[1]]
known <- c("unit", "integration", "regression")
suites <- if (identical(suite, "all")) known else suite
if (!all(suites %in% known)) {
  message("usage: Rscript run_tests.R <unit|integration|regression|all>")
  quit(status = 2)
}

# The folder that contains this script, whatever the working directory.
script_arg <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
root <- if (length(script_arg) == 1) dirname(normalizePath(sub("^--file=", "", script_arg))) else getwd()

source(file.path(root, "load_all.R"))
source(file.path(root, "tests", "helpers.R"))
#' Run the selected suites and return TRUE when everything passed.
#'
#' Wrapped in a function so `local_edition(3)` (testthat's current
#' behaviour for expect_equal and friends) is scoped to this call.
#'
#' @param suites Character vector of suite names.
#' @return TRUE if no test failed or errored.
run_suites <- function(suites) {
  testthat::local_edition(3)
  all_passed <- TRUE
  for (name in suites) {
    cat(sprintf("\n==> %s tests\n", name))
    results <- testthat::test_dir(
      file.path(root, "tests", name),
      reporter = "summary",
      env = globalenv(),
      stop_on_failure = FALSE  # we decide the exit status below, after printing counts
    )
    df <- as.data.frame(results)
    n_failed <- sum(df$failed) + sum(df$error)
    cat(sprintf("%s: %d test blocks, %d expectations, %d failed, %d skipped\n",
                name, nrow(df), sum(df$nb), n_failed, sum(df$skipped)))
    if (n_failed > 0) all_passed <- FALSE
  }
  all_passed
}

passed <- run_suites(suites)
quit(status = if (passed) 0 else 1)
