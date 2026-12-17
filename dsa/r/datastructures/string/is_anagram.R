# datastructures/string/is_anagram.R
#
# Author: Animesh Kumar Dubey

#' Whether two strings are anagrams: the same multiset of characters.
#'
#' Case-sensitive, and spaces and punctuation count like any other
#' character ("Listen" and "silent" are NOT anagrams; "a b" and "ba" are not
#' either).
#'
#' How: a COUNT TABLE. Count every character code in `a` and in `b` and
#' compare the two tables. `tabulate()` does the counting loop in one call:
#' `tabulate(codes, nbins)` returns how often each code 1..nbins occurs.
#' Sorting both strings and comparing would also work, in O(n log n).
#'
#' Complexity: O(n + alphabet size) time, O(alphabet size) space.
#'
#' @param a,b Single strings.
#' @return TRUE or FALSE.
#' @examples
#' is_anagram("listen", "silent")   # TRUE
#' is_anagram("rat", "car")         # FALSE
is_anagram <- function(a, b) {
  ds_check_string(a, "a")
  ds_check_string(b, "b")
  codes_a <- utf8ToInt(a)
  codes_b <- utf8ToInt(b)
  if (length(codes_a) != length(codes_b)) return(FALSE)   # cheap early exit
  if (length(codes_a) == 0L) return(TRUE)
  nbins <- max(codes_a, codes_b)
  identical(tabulate(codes_a, nbins), tabulate(codes_b, nbins))
}
