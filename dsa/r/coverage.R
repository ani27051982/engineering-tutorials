#!/usr/bin/env Rscript
# coverage.R
#
# Line coverage of the R DSA lessons (common/, datastructures/, algorithms/; not the
# tests) over all three suites, measured with covr:
#
#   Rscript coverage.R          # or: make coverage
#
# covr::file_coverage() sources every lesson file (in load_all.R's order, with source
# references kept), instruments every function and R6 method, then runs the unit,
# integration and regression suites against the instrumented code. It prints the
# figure per file and writes the overall line percentage to coverage-percent.txt,
# which CI gates at 90%. A failing test fails this script too.
#
# Author: Animesh Kumar Dubey

suppressPackageStartupMessages({
  library(testthat)
  library(jsonlite)
  library(R6)
  library(covr)
})

script_arg <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
root <- if (length(script_arg) == 1) dirname(normalizePath(sub("^--file=", "", script_arg))) else getwd()

# load_all.R defines dsa_r_source_files() (the load order) and DSA_R_ROOT.
source(file.path(root, "load_all.R"))
lesson_files <- file.path(root, dsa_r_source_files(root))

# The "test file" covr runs inside the instrumented environment: the same three suites
# run_tests.R runs, against that environment.
driver <- tempfile("dsa-r-coverage-", fileext = ".R")
writeLines(c(
  "coverage_env <- environment()",
  "sys.source(file.path(DSA_R_ROOT, 'tests', 'helpers.R'), envir = coverage_env, keep.source = FALSE)",
  "local({",
  "  testthat::local_edition(3)",
  "  for (suite in c('unit', 'integration', 'regression')) {",
  "    results <- testthat::test_dir(file.path(DSA_R_ROOT, 'tests', suite), env = coverage_env,",
  "                                  reporter = 'summary', stop_on_failure = FALSE)",
  "    df <- as.data.frame(results)",
  "    failed <- sum(df$failed) + sum(df$error)",
  "    cat(sprintf('%s: %d test blocks, %d failed\\n', suite, nrow(df), failed))",
  "    if (failed > 0) stop(suite, ' tests failed under coverage')",
  "  }",
  "})"
), driver)

cov <- covr::file_coverage(lesson_files, driver, parent_env = globalenv())
print(cov, group = "filename")
percent <- covr::percent_coverage(cov)
cat(sprintf("\nR DSA line coverage: %.2f%%\n", percent))
writeLines(sprintf("%.2f", percent), file.path(root, "coverage-percent.txt"))
