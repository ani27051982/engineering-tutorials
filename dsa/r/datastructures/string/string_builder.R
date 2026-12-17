# datastructures/string/string_builder.R
#
# A mutable character buffer with an explicit capacity, the idea behind
# Java's StringBuilder and .NET's StringBuilder.
#
# Why bother? R strings are immutable values: `s <- paste0(s, "x")` in a loop
# builds a brand-new string each time, copying everything so far, so n
# appends cost O(n^2). A builder keeps the characters in a buffer with spare
# room and only copies when the buffer has to grow; doubling the capacity
# makes appends amortised O(length of the appended text).
#
# Representation: `buf` is a character vector of `capacity` slots, one
# character per slot; the text is buf[1..len]. (Idiomatic R would collect
# pieces in a list and paste0(collapse = "") once at the end; the buffer
# version is shown here because it is what other languages do.)
#
# Invariants: 0 <= len <= capacity; capacity starts at 16 and only doubles
# (repeatedly, until the new text fits); clear() keeps the capacity.
#
# Author: Animesh Kumar Dubey

#' Mutable string buffer with doubling capacity.
#'
#' Complexity (n = current length, k = length of the argument): `append`
#' amortised O(k); `insert`, `delete` O(n + k) (characters after the edit
#' point shift); `char_at`, `length`, `capacity`, `clear` O(1); `reverse`,
#' `to_string` O(n).
#'
#' @examples
#' sb <- StringBuilder$new()
#' sb$append("world"); sb$insert(0, "hello ")
#' sb$to_string()   # "hello world"
#' sb$delete(0, 6)  # removes [0, 6): "hello "
#' sb$char_at(0)    # "w"
StringBuilder <- R6::R6Class("StringBuilder",
  public = list(
    #' @description Create an empty builder with capacity 16.
    initialize = function() {
      private$buf <- character(16L)
      private$len <- 0L
    },

    #' @description Add `s` at the end, growing first if needed. Amortised O(k).
    #' @param s A single string.
    #' @return NULL, invisibly.
    append = function(s) self$insert(private$len, s),

    #' @description Insert `s` before position `i` (`i == length()` appends).
    #'   Growth is checked here too, not only in append. O(n + k).
    #' @param i 0-based position in `[0, length]`.
    #' @param s A single string.
    #' @return NULL, invisibly; `tutorial_index_error` when `i` is out of range.
    insert = function(i, s) {
      i <- check_index(i, private$len, upper_inclusive = TRUE)
      chars <- ds_string_chars(ds_check_string(s))
      k <- length(chars)
      if (k == 0L) return(invisible(NULL))
      private$ensure_capacity(private$len + k)
      buf <- private$buf
      private$buf <- NULL                      # detach: the writes below are in place
      tail_len <- private$len - i
      if (tail_len > 0L) buf[(i + k + 1L):(i + k + tail_len)] <- buf[(i + 1L):(i + tail_len)]  # shift right
      buf[(i + 1L):(i + k)] <- chars
      private$buf <- buf
      private$len <- private$len + k
      invisible(NULL)
    },

    #' @description Remove the characters in the half-open range `[start, end)`. O(n).
    #' @param start,end 0-based bounds with `0 <= start <= end <= length`.
    #' @return NULL, invisibly; `tutorial_index_error` otherwise.
    delete = function(start, end) {
      start <- check_index(start, private$len, upper_inclusive = TRUE)
      end <- check_index(end, private$len, upper_inclusive = TRUE)
      if (start > end) {
        raise_tutorial_error(sprintf("delete range [%d, %d) has start > end", start, end), "tutorial_index_error")
      }
      removed <- end - start
      if (removed == 0L) return(invisible(NULL))
      buf <- private$buf
      private$buf <- NULL
      tail_len <- private$len - end
      if (tail_len > 0L) buf[(start + 1L):(start + tail_len)] <- buf[(end + 1L):(end + tail_len)]  # shift left
      private$buf <- buf
      private$len <- private$len - removed
      invisible(NULL)
    },

    #' @description The character at position `i`. O(1).
    #' @param i 0-based position in `[0, length - 1]`.
    #' @return A one-character string; `tutorial_index_error` when out of range.
    char_at = function(i) {
      i <- check_index(i, private$len)
      private$buf[i + 1L]
    },

    #' @description Reverse the text in place. O(n).
    #' @return NULL, invisibly.
    reverse = function() {
      if (private$len > 1L) {
        buf <- private$buf
        private$buf <- NULL
        buf[seq_len(private$len)] <- rev(buf[seq_len(private$len)])
        private$buf <- buf
      }
      invisible(NULL)
    },

    #' @description Empty the text; the capacity stays. O(1).
    #' @return NULL, invisibly.
    clear = function() {
      private$len <- 0L
      invisible(NULL)
    },

    #' @description Number of characters. O(1).
    #' @return An integer.
    length = function() private$len,

    #' @description Number of character slots (16, 32, 64, ...). O(1).
    #' @return An integer.
    capacity = function() base::length(private$buf),

    #' @description The text as one string. O(n).
    #' @return A single string ("" when empty).
    to_string = function() paste0(private$buf[seq_len(private$len)], collapse = "")
  ),

  private = list(
    buf = NULL,
    len = 0L,

    # Double the capacity until `needed` characters fit (never shrinks).
    ensure_capacity = function(needed) {
      cap <- base::length(private$buf)
      if (needed <= cap) return(invisible(NULL))
      while (cap < needed) cap <- 2L * cap
      buf <- private$buf
      private$buf <- NULL
      base::length(buf) <- cap               # pads with NA; only buf[1..len] is ever read
      private$buf <- buf
    }
  )
)
