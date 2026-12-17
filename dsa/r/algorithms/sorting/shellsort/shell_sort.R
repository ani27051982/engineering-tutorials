# algorithms/sorting/shellsort/shell_sort.R
#
# Shell sort: insertion sort over elements `gap` apart, for a shrinking
# sequence of gaps that ends with 1.
#
# Contract shared by every sort in algorithms/sorting (see ../README.md):
#   * input: a numeric vector (or a list of numbers) without NA
#   * output: a NEW numeric vector in ascending order
#   * the input is never modified (R arguments are copy-on-modify, so writing
#     into the local copy can never reach the caller's vector)
#
# Author: Animesh Kumar Dubey

#' Shell sort with Shell's original gaps n %/% 2, n %/% 4, ..., 1.
#'
#' A gapped insertion sort makes every gap-th subsequence sorted ("gap-sorted").
#' Big gaps move far-away elements in few steps, so by the time the gap is 1
#' (a plain insertion sort, which is what guarantees correctness) the vector
#' is nearly sorted and the last pass is cheap. With these gaps the worst case
#' is O(n^2) (better sequences such as Ciura's reach about O(n^1.3) in
#' practice); O(1) extra space. NOT stable: elements jump over equal ones.
#'
#' @param xs Numeric vector.
#' @return A new sorted numeric vector.
#' @examples
#' shell_sort(c(23, 12, 1, 8, 34, 54, 2, 3))  # 1 2 3 8 12 23 34 54
shell_sort <- function(xs) {
  a <- as_numeric_vector(xs, "sort input")
  n <- length(a)
  gap <- n %/% 2L
  while (gap > 0L) {
    # gap = n %/% 2^k is always < n, so (gap + 1):n is never a backwards range.
    for (i in (gap + 1L):n) {
      x <- a[i]
      j <- i
      # Insertion sort on the chain i, i - gap, i - 2*gap, ...
      while (j > gap && x < a[j - gap]) {
        a[j] <- a[j - gap]
        j <- j - gap
      }
      a[j] <- x
    }
    gap <- gap %/% 2L
  }
  a
}
