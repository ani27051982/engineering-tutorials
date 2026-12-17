# algorithms/stringmatching/manacher/manacher.R
#
# Manacher's algorithm: the longest palindromic substring in linear time.
#
# Author: Animesh Kumar Dubey

#' Longest palindromic substring (leftmost on ties), by Manacher's algorithm.
#'
#' Steps:
#' 1. Interleave a separator: `"aba"` becomes `# a # b # a #`. Now every
#'    palindrome, odd or even length, has a single centre (a letter or a
#'    separator), so one loop handles both (looking only at letter centres
#'    misses `"bb"` in `"cbbd"`). Here the separator is the code 0, not a
#'    real character: separators only ever face separators, so it could not
#'    clash anyway, but a non-character makes that obvious.
#' 2. `p[i]` = radius of the palindrome centred at `t[i]`. Keep the
#'    palindrome reaching furthest right, `(center, right)`; inside it, the
#'    mirror `2 * center - i` gives a free lower bound
#'    `min(right - i, p[mirror])`; then expand by comparison.
#' 3. The radius equals the palindrome's length in `s`, and (0-based) it
#'    starts at `(i - p[i]) %/% 2`. Keep the largest radius; on equal length
#'    keep the smaller start (leftmost: `"babad"` gives `"bab"`).
#' O(n) time (`right` only moves forward), O(n) space.
#'
#' @param s A single string (ASCII).
#' @return The palindrome; `""` for `""`.
#' @examples
#' manacher("forgeeksskeegfor")  # "geeksskeeg"
manacher <- function(s) {
  if (!is.character(s) || length(s) != 1L || is.na(s)) raise_value_error("s must be a single string")
  codes <- utf8ToInt(s)
  n <- length(codes)
  if (n == 0L) return("")
  size <- 2L * n + 1L
  t <- integer(size)                 # 0 everywhere = separators ...
  t[2L * seq_len(n)] <- codes        # ... letters at even R positions
  p <- integer(size)
  center <- 0L
  right <- 0L                        # 0-based like i below
  for (i in 0:(size - 1L)) {
    r <- 0L
    if (i < right) r <- min(right - i, p[2L * center - i + 1L])
    while (i - r - 1L >= 0L && i + r + 1L < size && t[i - r] == t[i + r + 2L]) r <- r + 1L
    p[i + 1L] <- r                   # t[i - r - 1] (0-based) is t[i - r] in R
    if (i + r > right) {
      center <- i
      right <- i + r
    }
  }
  best_len <- 0L
  best_start <- 0L
  for (i in 0:(size - 1L)) {
    radius <- p[i + 1L]
    start <- (i - radius) %/% 2L     # 0-based start in s
    if (radius > best_len || (radius == best_len && start < best_start)) {
      best_len <- radius
      best_start <- start
    }
  }
  substr(s, best_start + 1L, best_start + best_len)
}
