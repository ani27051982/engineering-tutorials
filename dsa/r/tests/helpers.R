# tests/helpers.R
#
# Helpers shared by all three test suites. run_tests.R sources this file
# after load_all.R, so every test file can use these functions.

#' Read a shared fixture file from dsa/fixtures/regression.
#'
#' The path is relative to the language folder (`../fixtures/regression`),
#' as CONTRIBUTING.md requires. `simplifyVector = FALSE` keeps JSON arrays as
#' R lists, so `[]`, `null` and nested arrays survive unchanged.
#'
#' @param name File name without `.json`, e.g. "array".
#' @return The parsed JSON as nested R lists.
read_fixture <- function(name) {
  path <- file.path(DSA_R_ROOT, "..", "fixtures", "regression", paste0(name, ".json"))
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
#' called with those arguments. Any error becomes the string "error", which
#' is how the fixtures encode "this operation must fail".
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

#' Build a Graph from fixture fields.
#'
#' @param n Vertex count.
#' @param directed TRUE/FALSE.
#' @param edges List of `[u, v]` or `[u, v, w]`.
#' @return A Graph.
graph_from_edges <- function(n, directed, edges) {
  g <- Graph$new(n, directed = directed)
  for (e in edges) {
    if (length(e) >= 3L) g$add_edge(e[[1]], e[[2]], e[[3]]) else g$add_edge(e[[1]], e[[2]])
  }
  g
}
