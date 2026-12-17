# datastructures/rangequery/range_check.R
#
# Argument check shared by SegmentTree and FenwickTree. Ranges in this
# folder are INCLUSIVE at both ends and 0-based, like the fixtures.
#
# Author: Animesh Kumar Dubey

#' Check an inclusive 0-based range `[l, r]` of an array of length n.
#'
#' Shared by SegmentTree and FenwickTree.
#'
#' @param l,r Bounds.
#' @param n Array length.
#' @return NULL invisibly; `tutorial_index_error` unless `0 <= l <= r < n`,
#'   `tutorial_value_error` for non-whole numbers.
ds_range_check <- function(l, r, n) {
  check_index(l, n)
  check_index(r, n)
  if (l > r) raise_tutorial_error(sprintf("empty range [%s, %s]", format(l), format(r)), "tutorial_index_error")
  invisible(NULL)
}
