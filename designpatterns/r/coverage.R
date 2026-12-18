#!/usr/bin/env Rscript
# Line coverage of the R design-pattern lessons (not the tests) over all three suites,
# measured with covr:
#
#   Rscript coverage.R          # or: make coverage
#
# covr::file_coverage() sources every pattern file (load_all.R's list and order, with
# source references kept), instruments every function and R6 method, then runs the
# unit, integration and regression suites against the instrumented code, with the same
# fixture helpers run_tests.R provides. It prints the figure per file and writes the
# overall line percentage to coverage-percent.txt, which CI gates at 90%. A failing
# test fails this script too.
#
# Author: Animesh Kumar Dubey

suppressPackageStartupMessages({
  library(testthat)
  library(jsonlite)
  library(R6)
  library(covr)
})

script_arg <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
root <- if (length(script_arg)) dirname(normalizePath(sub("^--file=", "", script_arg[[1]]))) else normalizePath(".")

# load_all.R defines DESIGN_PATTERN_FILES (the load order); load it into a scratch
# environment only to read that list.
scratch <- new.env(parent = globalenv())
source(file.path(root, "load_all.R"), local = scratch)
DESIGN_PATTERN_FILES <- scratch$DESIGN_PATTERN_FILES  # some tests check this list
pattern_files <- file.path(root, DESIGN_PATTERN_FILES)
rm(scratch)

DESIGN_PATTERNS_ROOT <- root
fixture_root <- file.path(root, "..", "fixtures", "regression")

driver <- tempfile("dp-r-coverage-", fileext = ".R")
writeLines(c(
  "coverage_env <- environment()",
  # The helpers run_tests.R gives every test file.
  "fixture_path <- function(name) file.path(fixture_root, paste0(name, '.json'))",
  "load_fixture <- function(name) jsonlite::fromJSON(fixture_path(name), simplifyVector = FALSE)",
  "local({",
  "  testthat::local_edition(3)",
  "  for (suite in c('unit', 'integration', 'regression')) {",
  "    results <- testthat::test_dir(file.path(DESIGN_PATTERNS_ROOT, 'tests', suite), env = coverage_env,",
  "      reporter = testthat::SummaryReporter$new(show_praise = FALSE), stop_on_failure = FALSE)",
  "    df <- as.data.frame(results)",
  "    failed <- sum(df$failed) + sum(df$error)",
  "    cat(sprintf('\\n[%s] %d tests, %d failed\\n', suite, nrow(df), failed))",
  "    if (failed > 0) stop(suite, ' tests failed under coverage')",
  "  }",
  "})"
), driver)

cov <- covr::file_coverage(pattern_files, driver, parent_env = globalenv())
print(cov, group = "filename")
percent <- covr::percent_coverage(cov)
cat(sprintf("\nR design patterns line coverage: %.2f%%\n", percent))
writeLines(sprintf("%.2f", percent), file.path(root, "coverage-percent.txt"))
