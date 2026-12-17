# algorithms/sorting/core_sort_keys.R
#
# Support code for the stable sorts' `*_sort_by_key()` variants (not a
# lesson). A STABLE sort keeps records with equal keys in their input order;
# to show (and test) that, a sort has to order records by a key while never
# comparing anything else. Every `*_sort_by_key(records, key)` function in
# this category first turns the records into a plain numeric vector of keys
# with `core_sort_keys()`, sorts POSITIONS by those keys, and finally returns
# `records[positions]`. So the record itself (for example its tag) is never
# compared, exactly as the stability fixtures require.
#
# Author: Animesh Kumar Dubey

#' Extract one numeric key per record, checking it as we go.
#'
#' O(n) calls of `key`. The default key reads the first field, which suits
#' `list(key, tag)` records such as the ones in sorting.json.
#'
#' @param records A list of records (NULL or `list()` for none).
#' @param key Function of one record returning a single number.
#' @param whole TRUE when the sort needs whole-number keys (counting, radix).
#' @return A numeric vector with one key per record;
#'   `tutorial_value_error` for a bad record list or key.
#' @keywords internal
core_sort_keys <- function(records, key, whole = FALSE) {
  if (is.null(records)) return(numeric(0))
  if (!is.list(records)) raise_value_error("records must be a list")
  if (!is.function(key)) raise_value_error("key must be a function of one record")
  keys <- vapply(records, function(record) {
    k <- key(record)
    if (!is.numeric(k) || length(k) != 1L || is.na(k)) raise_value_error("key must return a single number")
    as.numeric(k)
  }, numeric(1), USE.NAMES = FALSE)
  if (whole && any(keys != floor(keys))) raise_value_error("this sort needs whole-number keys")
  keys
}

#' The default record key: the first field of a record.
#'
#' @param record A record such as `list(3, "c")`.
#' @return The record's first element.
#' @keywords internal
core_first_field <- function(record) record[[1]]
