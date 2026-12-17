# algorithms/slidingwindow/longestsubstringwithoutrepeats/longest_substring_without_repeats.R
#
# Variable-size sliding window with a "last seen at" table.
#
# Author: Animesh Kumar Dubey

#' Longest substring whose characters are all distinct (leftmost on ties).
#'
#' The window `start..i` never holds a repeated character. For each new
#' character `ch` at position `i`: if `ch` was last seen INSIDE the window
#' (`last[ch] >= start`), move `start` just past that position; a last
#' sighting before `start` is ignored, otherwise `start` would jump
#' BACKWARDS (`"abba"` would then give 3 instead of 2). Record the window
#' only when it is strictly longer than the best so far, which keeps the
#' leftmost answer on ties (`"pwwkew"` gives `"wke"`, not `"kew"`).
#' Characters are compared by code, so the check is case-sensitive.
#' O(n) time, O(alphabet) space for the table.
#'
#' @param s A single string (ASCII).
#' @return The substring (its length is `nchar()` of it); `""` for `""`.
#' @examples
#' longest_substring_without_repeats("abcabcbb")  # "abc"
longest_substring_without_repeats <- function(s) {
  if (!is.character(s) || length(s) != 1L || is.na(s)) raise_value_error("s must be a single string")
  codes <- utf8ToInt(s)
  if (length(codes) == 0L) return("")
  last <- rep(0L, max(codes))     # last[code] = 1-based position last seen; 0 = never
  start <- 1L
  best_start <- 1L
  best_len <- 0L
  for (i in seq_along(codes)) {
    ch <- codes[i]
    if (last[ch] >= start) start <- last[ch] + 1L   # 0 is never >= start
    last[ch] <- i
    if (i - start + 1L > best_len) {                 # strictly longer only
      best_start <- start
      best_len <- i - start + 1L
    }
  }
  substr(s, best_start, best_start + best_len - 1L)
}
