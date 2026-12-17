# tests/ds_fixture_support.R
#
# Test support for the data-structure lessons added in phase 2 (heap, trie,
# balanced trees, ...). Not a test file itself (testthat only runs files
# named test*.R), and not part of tests/helpers.R, which stays untouched.
# A test file loads it into its own environment with
#
#   source(file.path(DSA_R_ROOT, "tests", "ds_fixture_support.R"), local = TRUE)
#
# Why not normalize_value() from helpers.R? It flattens nested lists with
# unlist(), so [[1], [2, 3]] and [[1, 2], [3]] would compare equal, and it
# turns [[1, "R"]] into strings. The datastructures contract says every
# comparison is EXACT (nesting, numbers vs strings vs booleans, null), so
# these helpers compare structurally, guided by the shape of the fixture
# value. The one R-specific allowance: where the fixture has a JSON array,
# an R atomic vector is accepted as well as a list (a numeric(0) or
# character(0) also stands for []), and 1L equals 1.0. The elements of an
# atomic vector are scalars, so they never match a nested array.
#
# Author: Animesh Kumar Dubey

#' Exact structural comparison of an R result with a parsed fixture value.
#'
#' @param actual The R value produced by the lesson code.
#' @param expected The fixture value as parsed by jsonlite (simplifyVector = FALSE).
#' @return TRUE or FALSE.
ds_exact_equal <- function(actual, expected) {
  if (is.null(expected)) return(is.null(actual))
  if (is.list(expected)) {
    if (is.null(actual) || !(is.list(actual) || is.atomic(actual))) return(FALSE)
    if (length(actual) != length(expected)) return(FALSE)
    if (is.atomic(actual)) {
      # Elements of an atomic vector are scalars: no nested arrays, no nulls.
      if (any(vapply(expected, function(e) is.list(e) || is.null(e), logical(1)))) return(FALSE)
      actual <- as.list(unname(actual))
    }
    for (k in seq_along(expected)) {
      if (!ds_exact_equal(actual[[k]], expected[[k]])) return(FALSE)
    }
    return(TRUE)
  }
  if (is.null(actual) || is.list(actual) || !is.atomic(actual) || length(actual) != 1L || is.na(actual)) return(FALSE)
  if (is.numeric(expected)) return(is.numeric(actual) && actual == expected)
  if (is.logical(expected)) return(is.logical(actual) && actual == expected)
  if (is.character(expected)) return(is.character(actual) && identical(unname(actual), expected))
  FALSE
}

#' Expect an exact structural match (see ds_exact_equal).
#'
#' @param actual R result.
#' @param expected Fixture value.
#' @param label What is being compared, for the failure message.
ds_expect_exact <- function(actual, expected, label = "value") {
  show <- function(x) paste(deparse(x, width.cutoff = 500L), collapse = " ")
  testthat::expect(
    ds_exact_equal(actual, expected),
    sprintf("%s: got %s, expected %s", label, show(actual), show(expected))
  )
}

#' Replay every operation-script case under one key of a fixture file.
#'
#' One `test_that` per case. The object is built with the case's positional
#' `args` (none when the key is absent), every op is run with run_ops() from
#' tests/helpers.R (a `tutorial_error` becomes "error"), and each result is
#' compared exactly with ds_expect_exact().
#'
#' @param relative_path Path below dsa/fixtures/regression, e.g. "datastructures/heap.json".
#' @param cases_key The key holding the list of cases, e.g. "minheap".
#' @param constructor Function called with the case's args, e.g. `function() MinHeap$new()`.
#' @param label Prefix for the test names.
#' @return The number of cases, invisibly.
ds_replay_scripts <- function(relative_path, cases_key, constructor, label = cases_key) {
  cases <- read_fixture(relative_path)[[cases_key]]
  testthat::test_that(sprintf("%s: %s has cases", relative_path, cases_key), {
    testthat::expect_gt(length(cases), 0)
  })
  for (case in cases) {
    local({
      case <- case
      testthat::test_that(sprintf("%s fixture: %s", label, case$name), {
        obj <- do.call(constructor, if (is.null(case$args)) list() else case$args)
        actual <- run_ops(obj, case$ops)
        testthat::expect_length(actual, length(case$expected))
        for (k in seq_along(case$expected)) {
          ds_expect_exact(actual[[k]], case$expected[[k]],
                          sprintf("case '%s', op %d (%s)", case$name, k,
                                  paste(vapply(case$ops[[k]], function(a) paste(deparse(a), collapse = ""), ""), collapse = " ")))
        }
      })
    })
  }
  invisible(length(cases))
}

#' Replay every function case under one key of a fixture file.
#'
#' Each case is `{<input fields>, "expected"}`; `fn` is called with the
#' input fields as named arguments in the order given by `fields`. An
#' expected value of "error" means the call must signal a `tutorial_error`.
#'
#' @param relative_path Path below dsa/fixtures/regression.
#' @param cases_key The key holding the list of cases.
#' @param fn The function under test.
#' @param fields Character vector of input field names, in argument order.
#' @param convert Function applied to the result before comparing (default: identity).
#' @param label Prefix for the test names.
#' @return The number of cases, invisibly.
ds_replay_functions <- function(relative_path, cases_key, fn, fields, convert = identity,
                                label = cases_key) {
  cases <- read_fixture(relative_path)[[cases_key]]
  testthat::test_that(sprintf("%s: %s has cases", relative_path, cases_key), {
    testthat::expect_gt(length(cases), 0)
  })
  for (k in seq_along(cases)) {
    local({
      case <- cases[[k]]
      index <- k
      testthat::test_that(sprintf("%s fixture case %d", label, index), {
        args <- unname(case[fields])
        if (identical(case$expected, "error")) {
          testthat::expect_error(do.call(fn, args), class = "tutorial_error")
        } else {
          ds_expect_exact(convert(do.call(fn, args)), case$expected,
                          sprintf("%s case %d (%s)", label, index,
                                  paste(deparse(case[fields]), collapse = "")))
        }
      })
    })
  }
  invisible(length(cases))
}
