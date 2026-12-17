# tests/helpers.R
#
# Helpers shared by all three test suites. run_tests.R sources this file
# after load_all.R, so every test file can call these functions.
#
# This is the ONE shared test helper file. Lesson authors read it and call
# it; adding a lesson should never require editing it. The main entry points:
#
#   read_fixture("algorithms/sorting.json")     parse a shared fixture file
#   run_ops(obj, ops) + expect_script_matches() replay one operation script
#   test_fixture_scripts(path, new_object)      one test_that per op-script case
#   expect_sorts_like_fixture(sort_fn, name)    run sorting.json against a sort
#   test_sort_contract(sort_fn, name)           the unit tests every sort must pass
#   normalize_value(x)                          compare fixture values with R results
#
# Author: Animesh Kumar Dubey

#' Read a shared fixture file from dsa/fixtures/regression.
#'
#' The path is relative to `dsa/fixtures/regression`, so it reads the same as
#' the fixture tree: "datastructures/stack.json", "algorithms/graph.json".
#' The ".json" extension may be left out. `simplifyVector = FALSE` keeps JSON
#' arrays as R lists, so `[]`, `null` and nested arrays survive unchanged.
#'
#' @param relative_path Path below dsa/fixtures/regression, e.g. "algorithms/sorting.json".
#' @return The parsed JSON as nested R lists.
read_fixture <- function(relative_path) {
  if (!grepl("\\.json$", relative_path)) relative_path <- paste0(relative_path, ".json")
  path <- file.path(DSA_R_ROOT, "..", "fixtures", "regression", relative_path)
  if (!file.exists(path)) stop("read_fixture: no fixture file ", normalizePath(path, mustWork = FALSE))
  jsonlite::fromJSON(path, simplifyVector = FALSE)
}

#' Normalise a value so a fixture value and an R result can be compared.
#'
#' * NULL stays NULL (a mutator "returns nothing")
#' * a list of numbers (fixture array or a `to_list()` result) and an integer
#'   vector both become a double vector; `[]` becomes `numeric(0)`
#' * TRUE/FALSE and strings stay as they are
#'
#' @param x A fixture value or a result.
#' @return The normalised value.
normalize_value <- function(x) {
  if (is.null(x)) return(NULL)
  if (is.list(x)) {
    if (length(x) == 0L) return(numeric(0))
    x <- unlist(x)
  }
  if (is.numeric(x)) return(unname(as.numeric(x)))
  unname(x)
}

#' Apply a fixture operation script to a fresh object.
#'
#' Each op is `list("name", arg1, ...)`; the method of the same name is
#' called with those arguments. Any `tutorial_error` becomes the string
#' "error", which is how the fixtures encode "this operation must fail".
#'
#' @param obj An R6 object (a fresh DynamicArray, Stack, ...).
#' @param ops The `ops` list of one fixture case.
#' @return A list with one result per op.
run_ops <- function(obj, ops) {
  results <- vector("list", length(ops))
  for (k in seq_along(ops)) {
    op <- ops[[k]]
    method <- obj[[op[[1]]]]
    if (!is.function(method)) stop("fixture uses unknown operation: ", op[[1]])
    value <- tryCatch(do.call(method, op[-1]), tutorial_error = function(e) "error")
    # Single-bracket assignment so a NULL result is stored, not deleted.
    results[k] <- list(value)
  }
  results
}

#' Expect every op result of a script to match the fixture.
#'
#' @param actual Results from `run_ops`.
#' @param expected The fixture's `expected` list.
#' @param case_name Used in the failure message.
#' @param ops The ops, also for the failure message.
expect_script_matches <- function(actual, expected, case_name, ops) {
  testthat::expect_length(actual, length(expected))
  for (k in seq_along(expected)) {
    label <- sprintf("case '%s', op %d (%s)", case_name, k, paste(unlist(ops[[k]]), collapse = " "))
    testthat::expect_equal(normalize_value(actual[[k]]), normalize_value(expected[[k]]), label = label)
  }
}

#' Replay every operation-script case of a fixture file, one test each.
#'
#' For fixture files shaped `{"cases": [{"name", "ops", "expected"}, ...]}`
#' (or another key holding such a list). Adds a test that the list is not
#' empty, then one `test_that` per case on a fresh object.
#'
#' @param relative_path Path below dsa/fixtures/regression, e.g. "datastructures/stack.json".
#' @param new_object Function of no arguments returning a fresh object, e.g.
#'   `function() Stack$new()`.
#' @param cases_key Name of the list of cases in the file (default "cases").
#' @param label Prefix for the test names (default: the file name without ".json").
#' @return NULL, invisibly.
test_fixture_scripts <- function(relative_path, new_object, cases_key = "cases",
                                 label = sub("\\.json$", "", basename(relative_path))) {
  cases <- read_fixture(relative_path)[[cases_key]]
  testthat::test_that(sprintf("%s fixture has %s", label, cases_key), {
    testthat::expect_gt(length(cases), 0)
  })
  for (case in cases) {
    testthat::test_that(paste(label, "fixture:", case$name), {
      actual <- run_ops(new_object(), case$ops)
      expect_script_matches(actual, case$expected, case$name, case$ops)
    })
  }
  invisible(NULL)
}

#' Expect a sorting function to reproduce every case of algorithms/sorting.json.
#'
#' Call it inside a `test_that`, or use it from your own sort's regression
#' test file so the shared cases run against a new sort without editing
#' the existing sorting regression file.
#'
#' @param sort_fn A function taking a numeric vector and returning a new sorted one.
#' @param name The function's name, used in failure messages.
#' @return NULL, invisibly.
expect_sorts_like_fixture <- function(sort_fn, name) {
  for (case in read_fixture("algorithms/sorting.json")$cases) {
    testthat::expect_equal(sort_fn(case$input), normalize_value(case$expected),
                           label = sprintf("%s on '%s'", name, case$name))
  }
  invisible(NULL)
}

#' The unit tests every sort in algorithms/sorting must pass.
#'
#' Registers five `test_that` blocks: empty and single-element input,
#' duplicates and negatives, agreement with base::sort on seeded random input,
#' input left untouched, and input checking (list of numbers accepted, NA and
#' strings rejected with `tutorial_value_error`). Call it at the top level of
#' a unit test file; add sort-specific tests next to it.
#'
#' @param sort_fn The sorting function.
#' @param name Its name, used in the test names.
#' @return NULL, invisibly.
test_sort_contract <- function(sort_fn, name) {
  testthat::test_that(paste(name, "handles empty and single-element input"), {
    testthat::expect_equal(sort_fn(numeric(0)), numeric(0))
    testthat::expect_equal(sort_fn(c(7)), 7)
  })

  testthat::test_that(paste(name, "sorts duplicates and negatives"), {
    testthat::expect_equal(sort_fn(c(3, -1, 3, 0, -1)), c(-1, -1, 0, 3, 3))
    testthat::expect_equal(sort_fn(c(5, 4, 3, 2, 1)), 1:5)
  })

  testthat::test_that(paste(name, "agrees with base::sort on seeded random input"), {
    set.seed(42)
    for (trial in 1:20) {
      xs <- sample(-50:50, sample(0:40, 1), replace = TRUE)
      testthat::expect_equal(sort_fn(xs), as.numeric(sort(xs)))
    }
  })

  testthat::test_that(paste(name, "never modifies its input"), {
    xs <- c(3, 1, 2)
    sort_fn(xs)
    testthat::expect_equal(xs, c(3, 1, 2))
  })

  testthat::test_that(paste(name, "accepts a list of numbers and rejects NA"), {
    testthat::expect_equal(sort_fn(list(2L, 1L)), c(1, 2))
    testthat::expect_error(sort_fn(c(1, NA)), class = "tutorial_value_error")
    testthat::expect_error(sort_fn(c("b", "a")), class = "tutorial_value_error")
  })
  invisible(NULL)
}
