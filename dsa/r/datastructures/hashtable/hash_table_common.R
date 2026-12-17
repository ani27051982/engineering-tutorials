# datastructures/hashtable/hash_table_common.R
#
# Pieces shared by the two hash tables in this folder: the bucket function,
# the key check and the "key not found" error. Functions only (no classes),
# so the load order of the files in this folder does not matter.
#
# Author: Animesh Kumar Dubey

#' Bucket of an integer key: identity hash, then FLOORED modulo.
#'
#' The tutorial uses the key itself as its hash so the collisions in the
#' fixtures are easy to see: at capacity 8, the keys 1, 9, 17 and -7 all land
#' in bucket 1. The modulo must be floored (result in `[0, capacity)`); R's
#' `%%` already is, so `ds_hash_bucket(-1, 8)` is 7. A truncating `%` (C,
#' Java, JavaScript, Go) would give -1, an index outside the table.
#' O(1).
#'
#' @param key A whole number.
#' @param capacity Number of buckets or slots.
#' @return The 0-based bucket, a double in `[0, capacity)`.
ds_hash_bucket <- function(key, capacity) key %% capacity

#' Check that a hash-table key is a single whole number.
#'
#' @param key Candidate key.
#' @return `key` as a double; `tutorial_value_error` otherwise.
ds_hash_check_key <- function(key) {
  if (!is.numeric(key) || length(key) != 1L || !is.finite(key) || key != floor(key)) {
    raise_value_error("hash table keys must be single whole numbers")
  }
  as.numeric(key)
}

#' Signal that a key is not in a hash table.
#'
#' The condition class is `tutorial_key_error` (plus `tutorial_error`), the
#' R counterpart of Python's KeyError, so callers can tell "no such key" from
#' a malformed argument.
#'
#' @param key The missing key.
#' @return Never returns.
ds_hash_raise_missing <- function(key) {
  raise_tutorial_error(sprintf("key %s is not in the table", format(key)), "tutorial_key_error")
}

#' Sort key/value pairs by key and return them as a list of `list(key, value)`.
#'
#' Hash tables have no natural order, so `keys()` and `items()` sort: that
#' makes the output deterministic. O(n log n).
#'
#' @param keys Numeric vector of keys.
#' @param values List of values, parallel to `keys`.
#' @return A list of two-element lists, ascending by key.
ds_hash_sorted_items <- function(keys, values) {
  order_by_key <- order(keys, method = "radix")
  lapply(order_by_key, function(k) list(keys[[k]], values[[k]]))
}
