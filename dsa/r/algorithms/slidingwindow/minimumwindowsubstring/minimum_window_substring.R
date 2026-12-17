# algorithms/slidingwindow/minimumwindowsubstring/minimum_window_substring.R
#
# Variable-size sliding window: grow on the right until the window is valid,
# then shrink on the left while it stays valid.
#
# Author: Animesh Kumar Dubey

#' Shortest substring of `s` that contains every character of `t`.
#'
#' Multiplicity counts: for `t = "aa"` the window needs two "a". Matching
#' is case-sensitive. Bookkeeping:
#' * `need[ch]` = how many more `ch` the window needs (negative = surplus);
#' * `missing` = total characters of `t` still missing (window valid at 0).
#' Steps: move `right` over `s`; a character that was still needed lowers
#' `missing`. While `missing == 0`, record the window if it is STRICTLY
#' shorter than the best (keeps the leftmost on ties), then drop `s[left]`:
#' if that makes its count positive, the window is missing it again.
#' Each position enters and leaves the window once.
#' O(|s| + |t|) time, O(alphabet) space.
#'
#' @param s,t Single strings (ASCII).
#' @return The shortest window, leftmost on ties; `""` if there is none or
#'   if `t` is empty.
#' @examples
#' minimum_window_substring("ADOBECODEBANC", "ABC")  # "BANC"
minimum_window_substring <- function(s, t) {
  if (!is.character(s) || length(s) != 1L || is.na(s) ||
      !is.character(t) || length(t) != 1L || is.na(t)) {
    raise_value_error("s and t must be single strings")
  }
  sc <- utf8ToInt(s)
  tc <- utf8ToInt(t)
  if (length(tc) == 0L || length(sc) == 0L) return("")
  need <- integer(max(c(sc, tc)))
  for (ch in tc) need[ch] <- need[ch] + 1L
  missing <- length(tc)
  left <- 1L
  best_start <- 0L
  best_len <- .Machine$integer.max
  for (right in seq_along(sc)) {
    ch <- sc[right]
    if (need[ch] > 0L) missing <- missing - 1L
    need[ch] <- need[ch] - 1L
    while (missing == 0L) {
      if (right - left + 1L < best_len) {
        best_start <- left
        best_len <- right - left + 1L
      }
      out_ch <- sc[left]
      need[out_ch] <- need[out_ch] + 1L
      if (need[out_ch] > 0L) missing <- missing + 1L
      left <- left + 1L
    }
  }
  if (best_start == 0L) "" else substr(s, best_start, best_start + best_len - 1L)
}
