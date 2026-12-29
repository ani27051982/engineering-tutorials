# datastructures/hashtable/linear_probing_hash_table.R
#
# Hash table with OPEN ADDRESSING and LINEAR PROBING: every entry lives
# directly in the slot array. A key whose home slot is taken goes to the next
# slot, then the next, wrapping around ("probe sequence"
# bucket(k), bucket(k) + 1, ... mod capacity).
#
# Each slot is in one of three states, kept in parallel vectors:
#   slot_state[s] = EMPTY (never used since the last rebuild)
#                 = LIVE  (holds slot_keys[s] / slot_values[[s]])
#                 = TOMBSTONE (held an entry that was removed)
#
# Why tombstones? A lookup stops at the first EMPTY slot ("the key would have
# been stored here"). If `remove` turned a slot back into EMPTY, it could cut
# a probe chain in two: in the cluster 1, 9, 17 (all hashing to slot 1 at
# capacity 8), emptying 9's slot would make 17 unreachable. A tombstone keeps
# the chain connected; lookups walk past it, inserts may reuse it.
#
# Invariants (between any two public calls):
#   * every key is LIVE in at most one slot, reachable from its home slot
#     without crossing an EMPTY slot
#   * 4 * (count + tombstones) <= 3 * capacity, so at least a quarter of the
#     slots are EMPTY and every probe terminates
#   * capacity starts at 8 and only doubles; with the rule in put() it ends up
#     exactly the same as the chaining table's after the same operations
#
# Author: Animesh Kumar Dubey

#' Hash table with open addressing, linear probing and tombstones (integer keys).
#'
#' Complexity: `put`, `get`, `contains`, `remove` O(1) expected while the
#' table is at most 3/4 occupied, O(n) worst case (one long cluster); a `put`
#' that rebuilds is O(n), amortised O(1); `keys`, `items` O(n log n).
#'
#' @examples
#' t <- LinearProbingHashTable$new()
#' for (k in c(1, 9, 17)) t$put(k, k * 10)   # one cluster: slots 1, 2, 3
#' t$remove(9)                               # leaves a tombstone in slot 2
#' t$get(17)                                 # 170: the probe walks past it
LinearProbingHashTable <- R6::R6Class("LinearProbingHashTable",
  public = list(
    #' @description Create an empty table with 8 slots.
    initialize = function() {
      private$reset_slots(8L)
      private$count <- 0L
    },

    #' @description Insert or update. Expected O(1); a rebuild is O(n).
    #'
    #' 1. Probe until an EMPTY slot or the key, remembering the first
    #'    tombstone; found the key -> update and return FALSE.
    #' 2. A new key: if `4 * (size + tombstones + 1) > 3 * capacity`, rebuild
    #'    (double the capacity if `4 * (size + 1) > 3 * capacity`, else keep
    #'    it and just clear the tombstones), then store in the first EMPTY slot.
    #' 3. Otherwise reuse the first tombstone seen, or the EMPTY slot that
    #'    ended the probe.
    #' @param key A whole number.
    #' @param value Any value.
    #' @return TRUE if `key` was new, FALSE if its value was replaced.
    put = function(key, value) {
      key <- ds_hash_check_key(key)
      first_tombstone <- NA_integer_
      empty_slot <- NA_integer_
      for (s in private$probe(key)) {
        st <- private$slot_state[s]
        if (st == private$EMPTY) {
          empty_slot <- s
          break
        }
        if (st == private$TOMBSTONE) {
          if (is.na(first_tombstone)) first_tombstone <- s
        } else if (private$slot_keys[s] == key) {
          private$write(s, private$LIVE, key, value)
          return(FALSE)
        }
      }
      cap <- length(private$slot_state)
      if (4L * (private$count + private$tombstones + 1L) > 3L * cap) {
        new_cap <- if (4L * (private$count + 1L) > 3L * cap) 2L * cap else cap
        private$rebuild(new_cap)
        private$store_in_first_empty(key, value)
      } else if (!is.na(first_tombstone)) {
        private$write(first_tombstone, private$LIVE, key, value)
        private$tombstones <- private$tombstones - 1L
      } else {
        private$write(empty_slot, private$LIVE, key, value)
      }
      private$count <- private$count + 1L
      TRUE
    },

    #' @description Value stored under `key`. Expected O(1).
    #' @param key A whole number.
    #' @return The value; `tutorial_key_error` when `key` is absent.
    get = function(key) {
      key <- ds_hash_check_key(key)
      s <- private$find_slot(key)
      if (is.na(s)) ds_hash_raise_missing(key)
      private$slot_values[[s]]
    },

    #' @description Whether `key` is stored. Expected O(1).
    #' @param key A whole number.
    #' @return TRUE or FALSE.
    contains = function(key) {
      key <- ds_hash_check_key(key)
      !is.na(private$find_slot(key))
    },

    #' @description Delete `key`, leaving a TOMBSTONE (never an EMPTY slot). Expected O(1).
    #' @param key A whole number.
    #' @return TRUE if removed, FALSE if `key` was absent.
    remove = function(key) {
      key <- ds_hash_check_key(key)
      s <- private$find_slot(key)
      if (is.na(s)) return(FALSE)
      private$write(s, private$TOMBSTONE, NA_real_, NULL)
      private$count <- private$count - 1L
      private$tombstones <- private$tombstones + 1L
      TRUE
    },

    #' @description Number of stored keys. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Whether no key is stored. O(1).
    #' @return TRUE or FALSE.
    is_empty = function() private$count == 0L,

    #' @description Number of slots (8, 16, 32, ...). O(1).
    #' @return An integer.
    capacity = function() length(private$slot_state),

    #' @description All keys in ascending order. O(n log n).
    #' @return A numeric vector.
    keys = function() sort(private$slot_keys[private$slot_state == private$LIVE], method = "radix"),

    #' @description All entries as `list(key, value)` pairs, ascending by key. O(n log n).
    #' @return A list of two-element lists.
    items = function() {
      live <- which(private$slot_state == private$LIVE)
      ds_hash_sorted_items(private$slot_keys[live], private$slot_values[live])
    }
  ),

  private = list(
    EMPTY = 0L,
    LIVE = 1L,
    TOMBSTONE = 2L,
    slot_state = NULL,
    slot_keys = NULL,
    slot_values = NULL,
    count = 0L,
    tombstones = 0L,

    # All-EMPTY slot arrays of the given capacity.
    reset_slots = function(capacity) {
      private$slot_state <- rep(private$EMPTY, capacity)
      private$slot_keys <- rep(NA_real_, capacity)
      private$slot_values <- vector("list", capacity)
      private$tombstones <- 0L
    },

    # 1-based slot positions in probe order: home slot, then +1, +2, ...
    # wrapping. At most `capacity` of them, so a loop over it always ends.
    probe = function(key) {
      cap <- length(private$slot_state)
      ((ds_hash_bucket(key, cap) + seq_len(cap) - 1L) %% cap) + 1L
    },

    # 1-based slot holding `key`, or NA. Stops at the first EMPTY slot and
    # walks past tombstones.
    find_slot = function(key) {
      for (s in private$probe(key)) {
        st <- private$slot_state[s]
        if (st == private$EMPTY) return(NA_integer_)
        if (st == private$LIVE && private$slot_keys[s] == key) return(s)
      }
      NA_integer_
    },

    # Set one slot (detach, modify, re-attach each vector so the write is O(1)).
    write = function(s, new_state, key, value) {
      force(s)
      state <- private$slot_state; private$slot_state <- NULL
      state[s] <- new_state; private$slot_state <- state
      keys <- private$slot_keys; private$slot_keys <- NULL
      keys[s] <- key; private$slot_keys <- keys
      values <- private$slot_values; private$slot_values <- NULL
      values[s] <- list(value); private$slot_values <- values
    },

    store_in_first_empty = function(key, value) {
      for (s in private$probe(key)) {
        if (private$slot_state[s] == private$EMPTY) {
          private$write(s, private$LIVE, key, value)
          return(invisible(NULL))
        }
      }
    },

    # Re-insert the live entries (old slot order) into an all-EMPTY table.
    rebuild = function(capacity) {
      live <- which(private$slot_state == private$LIVE)
      old_keys <- private$slot_keys[live]
      old_values <- private$slot_values[live]
      private$reset_slots(capacity)
      for (pos in seq_along(old_keys)) private$store_in_first_empty(old_keys[[pos]], old_values[[pos]])
    }
  )
)
