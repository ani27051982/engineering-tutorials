# datastructures/binarysearchtree/binary_search_tree.R
#
# Unbalanced binary search tree of numbers.
#
# Nodes are environments (reference semantics, see linkedlist) with fields
# `value`, `left` and `right`.
#
# Invariant (the BST property): for every node, all values in its left
# subtree are smaller and all values in its right subtree are larger.
# Duplicates are rejected, so "smaller" and "larger" are strict.
#
# Why everything here is iterative: R caps nesting at 5,000 calls
# (options("expressions")) and its C stack usually runs out much earlier,
# after roughly a thousand nested calls of a function like height(). An
# *unbalanced* tree built from sorted input is a chain as deep as it is
# long, so a recursive height() or inorder() crashes with "C stack usage is
# too close to the limit". Walking with the tutorial Stack and Queue keeps
# the bookkeeping on the heap instead. A recursive version is shown in the
# README for comparison.
#
# Author: Animesh Kumar Dubey

#' Create one tree node.
#'
#' @param value The key stored in the node.
#' @return An environment with fields `value`, `left`, `right`.
#' @keywords internal
new_tree_node <- function(value) {
  node <- new.env(parent = emptyenv())
  node$value <- value
  node$left <- NULL
  node$right <- NULL
  node
}

#' Unbalanced binary search tree.
#'
#' Complexity with height h (h = log2 n when balanced, h = n for sorted
#' input): `insert`, `contains`, `remove`, `min`, `max` O(h); `height`,
#' `inorder`, `preorder` O(n); `size` O(1).
#'
#' @examples
#' t <- BinarySearchTree$new()
#' for (x in c(50, 30, 70)) t$insert(x)
#' t$inorder()     # 30 50 70
#' t$remove(50)    # TRUE (two children: replaced by in-order successor 70)
#' t$preorder()    # 70 30
BinarySearchTree <- R6::R6Class("BinarySearchTree",
  public = list(
    #' @description Create an empty tree.
    initialize = function() {
      private$root <- NULL
      private$count <- 0L
    },

    #' @description Insert `x` unless it is already present. O(h).
    #' @param x A single number.
    #' @return TRUE if inserted, FALSE if `x` was a duplicate.
    insert = function(x) {
      private$check_key(x)
      if (is.null(private$root)) {
        private$root <- new_tree_node(x)
        private$count <- 1L
        return(TRUE)
      }
      node <- private$root
      repeat {
        if (x == node$value) return(FALSE)
        if (x < node$value) {
          if (is.null(node$left)) { node$left <- new_tree_node(x); break }
          node <- node$left
        } else {
          if (is.null(node$right)) { node$right <- new_tree_node(x); break }
          node <- node$right
        }
      }
      private$count <- private$count + 1L
      TRUE
    },

    #' @description Whether `x` is in the tree. O(h).
    #' @param x A single number.
    #' @return TRUE or FALSE.
    contains = function(x) {
      private$check_key(x)
      node <- private$root
      while (!is.null(node)) {
        if (x == node$value) return(TRUE)
        node <- if (x < node$value) node$left else node$right
      }
      FALSE
    },

    #' @description Remove `x` if present. O(h).
    #'
    #' Three cases: a leaf is simply unlinked; a node with one child is
    #' replaced by that child; a node with two children takes the value of
    #' its **in-order successor** (the minimum of its right subtree), and the
    #' successor node, which never has a left child, is unlinked instead.
    #' @param x A single number.
    #' @return TRUE if removed, FALSE if absent.
    remove = function(x) {
      private$check_key(x)
      parent <- NULL
      node <- private$root
      while (!is.null(node) && x != node$value) {
        parent <- node
        node <- if (x < node$value) node$left else node$right
      }
      if (is.null(node)) return(FALSE)

      if (!is.null(node$left) && !is.null(node$right)) {
        # Two children: find the successor and its parent.
        succ_parent <- node
        succ <- node$right
        while (!is.null(succ$left)) {
          succ_parent <- succ
          succ <- succ$left
        }
        node$value <- succ$value
        # Now delete the successor node (it has at most a right child).
        parent <- succ_parent
        node <- succ
      }

      # `node` has at most one child here: splice it out.
      child <- if (is.null(node$left)) node$right else node$left
      if (is.null(parent)) {
        private$root <- child
      } else if (identical(parent$left, node)) {
        parent$left <- child
      } else {
        parent$right <- child
      }
      private$count <- private$count - 1L
      TRUE
    },

    #' @description Smallest value (leftmost node). O(h).
    #' @return A number; `tutorial_empty_error` on an empty tree.
    min = function() {
      if (is.null(private$root)) raise_empty_error("take min of")
      node <- private$root
      while (!is.null(node$left)) node <- node$left
      node$value
    },

    #' @description Largest value (rightmost node). O(h).
    #' @return A number; `tutorial_empty_error` on an empty tree.
    max = function() {
      if (is.null(private$root)) raise_empty_error("take max of")
      node <- private$root
      while (!is.null(node$right)) node <- node$right
      node$value
    },

    #' @description Number of nodes on the longest root-to-leaf path (empty tree = 0). O(n).
    #'
    #' Counted level by level with the tutorial Queue (breadth-first), so a
    #' degenerate tree thousands of levels deep is fine.
    #' @return An integer.
    height = function() {
      if (is.null(private$root)) return(0L)
      level <- Queue$new()
      level$enqueue(private$root)
      levels <- 0L
      while (!level$is_empty()) {
        levels <- levels + 1L
        # Drain exactly the nodes of the current level, queueing the next one.
        for (k in seq_len(level$size())) {
          node <- level$dequeue()
          if (!is.null(node$left)) level$enqueue(node$left)
          if (!is.null(node$right)) level$enqueue(node$right)
        }
      }
      levels
    },

    #' @description Number of values. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Values in sorted order (left, node, right). O(n).
    #' @return A numeric vector (length 0 for an empty tree).
    inorder = function() {
      out <- numeric(private$count)
      k <- 0L
      pending <- Stack$new()
      node <- private$root
      while (!is.null(node) || !pending$is_empty()) {
        # Go as far left as possible, remembering the path.
        while (!is.null(node)) {
          pending$push(node)
          node <- node$left
        }
        node <- pending$pop()
        k <- k + 1L
        out[k] <- node$value
        node <- node$right
      }
      out
    },

    #' @description Values in pre-order (node, left, right). O(n).
    #'
    #' Pre-order of a BST is enough to rebuild it, which is why the fixtures
    #' use it to check the exact shape after removals.
    #' @return A numeric vector.
    preorder = function() {
      out <- numeric(private$count)
      if (is.null(private$root)) return(out)
      k <- 0L
      pending <- Stack$new()
      pending$push(private$root)
      while (!pending$is_empty()) {
        node <- pending$pop()
        k <- k + 1L
        out[k] <- node$value
        # Push right first so the left subtree is popped (visited) first.
        if (!is.null(node$right)) pending$push(node$right)
        if (!is.null(node$left)) pending$push(node$left)
      }
      out
    }
  ),

  private = list(
    root = NULL,
    count = 0L,

    # Keys must be single, non-missing numbers, otherwise `<` and `==`
    # would silently return NA or vectors.
    check_key = function(x) {
      if (!is.numeric(x) || length(x) != 1L || is.na(x)) {
        raise_value_error("BST keys must be single, non-missing numbers")
      }
    }
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: insert, search, the three remove cases, traversals and the error paths.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/binarysearchtree/binary_search_tree.R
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

    cat("== Binary search tree ==\n")
    t <- BinarySearchTree$new()
    for (x in c(50, 30, 70, 60, 80)) t$insert(x)
    say("insert 50, 30, 70, 60, 80 -> inorder %s, preorder %s", fmt(t$inorder()), fmt(t$preorder()))
    show("insert(60) (duplicate)", t$insert(60))
    show("contains(60)", t$contains(60))
    show("contains(65)", t$contains(65))
    say("min/max/height/size -> %s / %s / %d / %d", fmt(t$min()), fmt(t$max()), t$height(), t$size())
    # Removing a node with two children copies its in-order successor (60) up.
    show("remove(50) (two children)", t$remove(50))
    say("after remove -> preorder %s", fmt(t$preorder()))
    show("remove(80) (leaf)", t$remove(80))
    show("remove(99) (absent)", t$remove(99))
    say("after removes -> inorder %s, height %d", fmt(t$inorder()), t$height())
    show("empty tree min()", BinarySearchTree$new()$min())  # error path
    show("insert(NA)", t$insert(NA))                       # error path
  })
}
