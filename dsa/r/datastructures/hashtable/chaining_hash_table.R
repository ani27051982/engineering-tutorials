# datastructures/hashtable/chaining_hash_table.R
#
# Hash table with SEPARATE CHAINING: an array of buckets, each bucket a small
# list ("chain") of the entries whose keys hash to it.
#
# Representation: `buckets` is an R list of `capacity` chains; a chain is
# `list(keys = <numeric vector>, values = <list>)`, the two kept parallel.
# Keys are whole numbers and use the identity hash with floored modulo
# (ds_hash_bucket() in hash_table_common.R).
#
# Invariants (between any two public calls):
#   * every key appears at most once in the whole table
#   * a key k lives in chain ds_hash_bucket(k, capacity) + 1 (R lists are 1-based)
#   * count == total number of entries; 4 * count <= 3 * capacity
#     (load factor at most 3/4, compared in integers so no rounding creeps in)
#   * capacity starts at 8 and only ever doubles
#
# Why resize at all? The expected chain length is count / capacity, the
# LOAD FACTOR. Keeping it bounded keeps every operation O(1) on average.
#
# Author: Animesh Kumar Dubey

#' Hash table with separate chaining (integer keys, any values).
#'
#' Complexity: `put`, `get`, `contains`, `remove` O(1) expected (chain length
#' is the load factor, at most 3/4), O(n) worst case when every key collides;
#' a `put` that resizes is O(n), amortised O(1); `size`, `is_empty`,
#' `capacity` O(1); `keys`, `items` O(n log n) because they sort.
#'
#' @examples
#' t <- ChainingHashTable$new()
#' t$put(1, 10); t$put(9, 90)   # 1 and 9 collide at capacity 8
#' t$get(9)                     # 90
#' t$put(1, 11)                 # FALSE: an update, not a new key
#' t$keys()                     # 1 9
ChainingHashTable <- R6::R6Class("ChainingHashTable",
  public = list(
    #' @description Create an empty table with 8 buckets.
    initialize = function() {
      private$buckets <- private$empty_buckets(8L)
      private$count <- 0L
    },

    #' @description Insert or update. Expected O(1); a resize is O(n).
    #' @param key A whole number.
    #' @param value Any value.
    #' @return TRUE if `key` was new, FALSE if its value was replaced
    #'   (an update never resizes and never changes `size()`).
    put = function(key, value) {
      key <- ds_hash_check_key(key)
      b <- private$bucket_of(key)
      chain <- private$buckets[[b]]
      pos <- match(key, chain$keys)
      if (!is.na(pos)) {
        chain$values[pos] <- list(value)
        private$set_chain(b, chain)
        return(FALSE)
      }
      # A new key: grow first if storing it would push the load factor past 3/4.
      if (4L * (private$count + 1L) > 3L * length(private$buckets)) {
        private$grow()
        b <- private$bucket_of(key)   # the capacity changed, so the bucket did too
        chain <- private$buckets[[b]]
      }
      chain$keys <- c(chain$keys, key)          # new entries go to the END of the chain
      chain$values <- c(chain$values, list(value))
      private$set_chain(b, chain)
      private$count <- private$count + 1L
      TRUE
    },

    #' @description Value stored under `key`. Expected O(1).
    #' @param key A whole number.
    #' @return The value; `tutorial_key_error` when `key` is absent.
    get = function(key) {
      key <- ds_hash_check_key(key)
      chain <- private$buckets[[private$bucket_of(key)]]
      pos <- match(key, chain$keys)
      if (is.na(pos)) ds_hash_raise_missing(key)
      chain$values[[pos]]
    },

    #' @description Whether `key` is stored. Expected O(1).
    #' @param key A whole number.
    #' @return TRUE or FALSE.
    contains = function(key) {
      key <- ds_hash_check_key(key)
      key %in% private$buckets[[private$bucket_of(key)]]$keys
    },

    #' @description Delete `key` and its value. Expected O(1). Never shrinks.
    #' @param key A whole number.
    #' @return TRUE if removed, FALSE if `key` was absent.
    remove = function(key) {
      key <- ds_hash_check_key(key)
      b <- private$bucket_of(key)
      chain <- private$buckets[[b]]
      pos <- match(key, chain$keys)
      if (is.na(pos)) return(FALSE)
      chain$keys <- chain$keys[-pos]
      chain$values <- chain$values[-pos]
      private$set_chain(b, chain)
      private$count <- private$count - 1L
      TRUE
    },

    #' @description Number of stored keys. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Whether no key is stored. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$count == 0L,

    #' @description Number of buckets (8, 16, 32, ...). O(1).
    #' @return An integer.
    capacity = function() length(private$buckets),

    #' @description All keys in ascending order. O(n log n).
    #' @return A numeric vector.
    keys = function() {
      all_keys <- unlist(lapply(private$buckets, `[[`, "keys"))
      if (is.null(all_keys)) numeric(0) else sort(all_keys, method = "radix")
    },

    #' @description All entries as `list(key, value)` pairs, ascending by key. O(n log n).
    #' @return A list of two-element lists.
    items = function() {
      all_keys <- unlist(lapply(private$buckets, `[[`, "keys"))
      all_values <- do.call(c, lapply(private$buckets, `[[`, "values"))
      if (is.null(all_keys)) return(list())
      ds_hash_sorted_items(all_keys, all_values)
    }
  ),

  private = list(
    buckets = NULL,
    count = 0L,

    # `capacity` empty chains.
    empty_buckets = function(capacity) {
      rep(list(list(keys = numeric(0), values = list())), capacity)
    },

    # 1-based list position of the chain for `key`.
    bucket_of = function(key) ds_hash_bucket(key, length(private$buckets)) + 1L,

    # Replace chain `b` without copying the whole bucket list (detach, modify, re-attach).
    set_chain = function(b, chain) {
      force(b)
      buckets <- private$buckets
      private$buckets <- NULL
      buckets[[b]] <- chain
      private$buckets <- buckets
    },

    # Double the capacity and re-bucket every entry: old buckets 0..cap-1,
    # each chain front to back, appended to the END of its new chain.
    # Every entry must move because its bucket depends on the capacity.
    grow = function() {
      old <- private$buckets
      private$buckets <- private$empty_buckets(2L * length(old))
      for (chain in old) {
        for (pos in seq_along(chain$keys)) {
          b <- private$bucket_of(chain$keys[[pos]])
          target <- private$buckets[[b]]
          target$keys <- c(target$keys, chain$keys[[pos]])
          target$values <- c(target$values, chain$values[pos])
          private$set_chain(b, target)
        }
      }
    }
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: put, get, update, remove and resizing in both hash tables.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/hashtable/chaining_hash_table.R
#'
#' The block runs only when Rscript executes this file as a script, where
#' `sys.nframe()` is 0. load_all.R, run_tests.R and
#' dsa_r_check_unique_names() source the file from inside a function
#' (`sys.nframe() > 0`), so for them it does nothing; the demo's helpers live
#' inside local() so it adds no top-level names either.
if (sys.nframe() == 0L) {
  # Load every lesson the way the tests do. source() runs at top level so
  # that load_all.R can find its own folder from the path it was given.
  source(local({
    script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)[[1L]]
    dir <- dirname(normalizePath(sub("^--file=", "", script)))
    while (!file.exists(file.path(dir, "load_all.R"))) {
      if (identical(dirname(dir), dir)) stop("cannot find load_all.R above ", script)
      dir <- dirname(dir)
    }
    file.path(dir, "load_all.R")
  }))
  local({
    # fmt(): one value as text; vectors and lists in [..], strings quoted.
    fmt <- function(x) {
      if (is.null(x)) return("NULL")
      if (is.environment(x)) return(paste0("<", class(x)[[1L]], ">"))
      if (is.list(x)) return(paste0("[", paste(vapply(x, fmt, ""), collapse = ", "), "]"))
      text <- if (is.character(x)) sprintf("\"%s\"", x) else
        vapply(x, function(v) format(v, scientific = FALSE, digits = 10), "")
      if (length(x) == 1L) text else paste0("[", paste(text, collapse = ", "), "]")
    }
    # show(): print "label -> value"; a tutorial error is caught and printed,
    # so the demo can show an error path and keep going.
    show <- function(label, expr) {
      value <- tryCatch(fmt(expr), tutorial_error = function(e) paste("error:", conditionMessage(e)))
      cat(label, " -> ", value, "\n", sep = "")
    }
    say <- function(...) cat(sprintf(...), "\n", sep = "")

    cat("== Hash table (separate chaining and linear probing) ==\n")
    h <- ChainingHashTable$new()
    show("chaining: put(1, \"one\")", h$put(1, "one"))
    show("chaining: put(1, \"uno\") (update)", h$put(1, "uno"))
    show("chaining: get(1)", h$get(1))
    for (k in 2:7) h$put(k, k * 10)
    # The 7th key pushed the load factor past 3/4 of 8 buckets, so it doubled.
    say("chaining: 7 keys -> size %d, capacity %d, keys %s", h$size(), h$capacity(), fmt(h$keys()))
    show("chaining: remove(3)", h$remove(3))
    show("chaining: contains(3)", h$contains(3))

    p <- LinearProbingHashTable$new()
    for (k in c(1, 9, 17)) p$put(k, k * 10)  # 1, 9, 17 all hash to slot 1: one cluster
    show("probing: remove(9)", p$remove(9))
    # Slot 2 is now a tombstone, so the probe for 17 keeps walking past it.
    show("probing: get(17)", p$get(17))
    show("probing: items", p$items())
    show("empty table is_empty()", LinearProbingHashTable$new()$is_empty())
    show("probing: get(9)", p$get(9))      # error path: tutorial_key_error
    show("chaining: put(1.5, 0)", h$put(1.5, 0))  # error path: keys are whole numbers
  })
}
