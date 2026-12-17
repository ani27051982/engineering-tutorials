# datastructures/trie/trie.R
#
# Trie (prefix tree) of strings. Each node stands for one prefix; the edge
# to a child is labelled with one character, so the path from the root to a
# node spells that node's prefix. The root is the empty prefix "".
#
# Each node is an environment with three fields:
#   children     another environment used as a hash map: character -> child node.
#                Words may contain any ASCII character (upper and lower case,
#                digits, punctuation), so an array of 26 slots would not do.
#   is_word      TRUE when the node's prefix is itself a stored word
#   words_below  number of stored words that start with the node's prefix
#                (the node's own word included): count_prefix() is then O(L)
#
# Invariants (between any two public calls):
#   * every node except the root lies on the path of at least one stored
#     word (words_below >= 1): delete() PRUNES nodes that no longer do, so
#     node_count() == 1 + number of distinct non-empty prefixes of stored words
#   * root$words_below == size()
#   * the empty string is a valid word, stored as root$is_word
#
# Author: Animesh Kumar Dubey

#' Create one trie node.
#'
#' @return An environment with fields `children` (an empty environment),
#'   `is_word` (FALSE) and `words_below` (0).
#' @keywords internal
ds_new_trie_node <- function() {
  node <- new.env(parent = emptyenv())
  node$children <- new.env(parent = emptyenv())
  node$is_word <- FALSE
  node$words_below <- 0L
  node
}

#' Split a word into single characters, after checking it is one string.
#'
#' @param word Candidate word.
#' @return A character vector of single characters (`character(0)` for "").
#' @keywords internal
ds_trie_chars <- function(word) {
  if (!is.character(word) || length(word) != 1L || is.na(word)) raise_value_error("words must be single strings")
  strsplit(word, "", fixed = TRUE)[[1L]]
}

#' Trie of strings with prefix queries and pruning delete.
#'
#' Complexity, with L the length of the word or prefix: `insert`, `search`,
#' `starts_with`, `count_prefix`, `delete` O(L); `autocomplete` O(L + size of
#' the subtree below the prefix, times the sort of each node's children);
#' `size`, `node_count` O(1).
#'
#' @examples
#' t <- Trie$new()
#' for (w in c("car", "cart", "care", "dog")) t$insert(w)
#' t$autocomplete("car")    # "car" "care" "cart"
#' t$count_prefix("ca")     # 3
#' t$delete("cart")         # TRUE; the node for "cart" is pruned
#' t$starts_with("cart")    # FALSE
Trie <- R6::R6Class("Trie",
  public = list(
    #' @description Create an empty trie (only the root node).
    initialize = function() {
      private$root <- ds_new_trie_node()
      private$nodes <- 1L
    },

    #' @description Add `word`, creating the missing nodes along its path. O(L).
    #' @param word A single string ("" allowed).
    #' @return TRUE if the word is new, FALSE if it was already stored.
    insert = function(word) {
      chars <- ds_trie_chars(word)
      if (self$search(word)) return(FALSE)   # check first, so counters only change for new words
      node <- private$root
      node$words_below <- node$words_below + 1L
      for (ch in chars) {
        child <- get0(ch, envir = node$children, inherits = FALSE)
        if (is.null(child)) {
          child <- ds_new_trie_node()
          assign(ch, child, envir = node$children)
          private$nodes <- private$nodes + 1L
        }
        node <- child
        node$words_below <- node$words_below + 1L
      }
      node$is_word <- TRUE
      TRUE
    },

    #' @description Whether `word` itself is stored (not just a prefix of one). O(L).
    #' @param word A single string.
    #' @return TRUE or FALSE.
    search = function(word) {
      node <- private$walk(ds_trie_chars(word))
      !is.null(node) && node$is_word
    },

    #' @description Whether SOME stored word starts with `prefix`. O(L).
    #'   On an empty trie even "" gives FALSE: there is no word to start with it.
    #' @param prefix A single string.
    #' @return TRUE or FALSE.
    starts_with = function(prefix) self$count_prefix(prefix) > 0L,

    #' @description Number of stored words starting with `prefix` ("" gives `size()`). O(L).
    #' @param prefix A single string.
    #' @return An integer.
    count_prefix = function(prefix) {
      node <- private$walk(ds_trie_chars(prefix))
      if (is.null(node)) 0L else node$words_below
    },

    #' @description All stored words starting with `prefix` (the prefix itself
    #'   included when stored), sorted by character code ("Band" < "b" < "ban").
    #'   A depth-first walk that visits children in code order and emits a
    #'   node's word before its children's yields exactly that order. O(L + k)
    #'   for a subtree of k nodes (plus sorting each node's child labels).
    #' @param prefix A single string.
    #' @return A character vector.
    autocomplete = function(prefix) {
      start <- private$walk(ds_trie_chars(prefix))
      if (is.null(start)) return(character(0))
      out <- character(0)
      pending <- Stack$new()
      pending$push(list(node = start, text = prefix))
      while (!pending$is_empty()) {
        item <- pending$pop()
        if (item$node$is_word) out[length(out) + 1L] <- item$text
        # Byte (C-locale) order, whatever the machine's locale; pushed in
        # reverse so the smallest label is popped first.
        labels <- sort(ls(item$node$children, all.names = TRUE, sorted = FALSE), method = "radix")
        for (ch in rev(labels)) {
          pending$push(list(node = get(ch, envir = item$node$children), text = paste0(item$text, ch)))
        }
      }
      out
    },

    #' @description Remove `word` and prune every node that no longer lies on
    #'   the path of a stored word (the root always stays). Nodes shared with
    #'   other words (e.g. "an" inside "ant") keep living. O(L).
    #' @param word A single string.
    #' @return TRUE if the word was stored, FALSE otherwise.
    delete = function(word) {
      chars <- ds_trie_chars(word)
      if (!self$search(word)) return(FALSE)
      node <- private$root
      node$words_below <- node$words_below - 1L
      for (ch in chars) {
        child <- get(ch, envir = node$children)
        child$words_below <- child$words_below - 1L
        if (child$words_below == 0L) {
          # No stored word passes through `child` any more: cut off the whole
          # branch below it (its nodes form a single path, all now unused).
          rm(list = ch, envir = node$children)
          private$nodes <- private$nodes - private$branch_size(child)
          return(TRUE)
        }
        node <- child
      }
      node$is_word <- FALSE
      TRUE
    },

    #' @description Number of stored words. O(1).
    #' @return An integer.
    size = function() private$root$words_below,

    #' @description Number of nodes, root included:
    #'   `1 + number of distinct non-empty prefixes of stored words`. O(1).
    #' @return An integer.
    node_count = function() private$nodes
  ),

  private = list(
    root = NULL,
    nodes = 1L,

    # Node reached by following `chars` from the root, or NULL.
    walk = function(chars) {
      node <- private$root
      for (ch in chars) {
        node <- get0(ch, envir = node$children, inherits = FALSE)
        if (is.null(node)) return(NULL)
      }
      node
    },

    # Number of nodes in the subtree rooted at `node`.
    branch_size = function(node) {
      total <- 0L
      pending <- Stack$new()
      pending$push(node)
      while (!pending$is_empty()) {
        current <- pending$pop()
        total <- total + 1L
        for (child in mget(ls(current$children, all.names = TRUE), envir = current$children)) pending$push(child)
      }
      total
    }
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: insert, search, prefix counts, autocomplete and delete with pruning.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/trie/trie.R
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

    cat("== Trie ==\n")
    t <- Trie$new()
    for (w in c("car", "cart", "care", "dog")) t$insert(w)
    say("insert car, cart, care, dog -> size %d, node_count %d", t$size(), t$node_count())
    show("insert(\"car\") (duplicate)", t$insert("car"))
    show("search(\"ca\")", t$search("ca"))  # a prefix, not a stored word
    show("starts_with(\"ca\")", t$starts_with("ca"))
    show("count_prefix(\"ca\")", t$count_prefix("ca"))
    show("autocomplete(\"car\")", t$autocomplete("car"))
    show("delete(\"cart\")", t$delete("cart"))
    # "cart" had its own node for the final t, which delete removed.
    show("starts_with(\"cart\")", t$starts_with("cart"))
    show("node_count()", t$node_count())
    show("count_prefix(\"\")", t$count_prefix(""))  # edge case: every word
    show("insert(42)", t$insert(42))               # error path
  })
}
