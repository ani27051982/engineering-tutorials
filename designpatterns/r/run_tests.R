#!/usr/bin/env Rscript
# Run one test suite: Rscript run_tests.R unit|integration|regression
#
# All topic code is sourced into one environment (via load_all.R) and every
# test file runs in a child of it, so tests see the tutorial functions without
# a package build. The process exits non-zero if any expectation fails or a
# test errors, which is what `make` needs.
#
# Author: Animesh Kumar Dubey

suppressPackageStartupMessages({
  library(testthat)
  library(jsonlite)
  library(R6)
})

args <- commandArgs(trailingOnly = TRUE)
suites <- c("unit", "integration", "regression")
if (length(args) != 1 || !args[[1]] %in% suites) {
  message("usage: Rscript run_tests.R <", paste(suites, collapse = "|"), ">")
  quit(status = 2)
}
suite <- args[[1]]

# Resolve the language folder from this script's own path so the runner works
# from any working directory.
script_arg <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
root <- if (length(script_arg)) dirname(normalizePath(sub("^--file=", "", script_arg[[1]]))) else normalizePath(".")

env <- new.env(parent = globalenv())
source(file.path(root, "load_all.R"), local = env)

#' Path of a shared fixture, relative to this language folder:
#' ../fixtures/regression/<name>.json
env$fixture_path <- function(name) {
  file.path(root, "..", "fixtures", "regression", paste0(name, ".json"))
}
#' Load a shared fixture as nested lists (no simplification, so JSON arrays
#' stay lists and `null` stays NULL).
env$load_fixture <- function(name) {
  jsonlite::fromJSON(env$fixture_path(name), simplifyVector = FALSE)
}

results <- testthat::test_dir(
  file.path(root, "tests", suite),
  env = env,
  reporter = testthat::SummaryReporter$new(show_praise = FALSE),
  stop_on_failure = FALSE
)

df <- as.data.frame(results)
n_tests <- nrow(df)
n_expect <- sum(df$nb)
n_failed <- sum(df$failed)
n_error <- sum(df$error)
n_skipped <- sum(df$skipped)
n_warn <- sum(df$warning)
cat(sprintf("\n[%s] %d tests, %d expectations, %d failed, %d errored, %d skipped, %d warnings\n",
            suite, n_tests, n_expect, n_failed, n_error, n_skipped, n_warn))
# Warnings fail the run too: in teaching code a warning (e.g. integer
# overflow -> NA) is almost always a bug waiting to happen.
if (n_failed > 0 || n_error > 0 || n_warn > 0 || n_tests == 0) quit(status = 1)
