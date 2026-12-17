# datastructures/binarytree/binary_tree.R
#
# A plain binary tree (NOT ordered: any value can sit anywhere), built from a
# LeetCode-style level-order list such as list(1, NULL, 2, 3).
#
# Nodes are the same environments as in the binary search tree lesson
# (`new_tree_node()`: fields value, left, right), so changing a child is
# visible through every reference to the node.
#
# The lesson shows each depth-first traversal twice:
#   * recursive (`preorder()`, ...): short and close to the definition, but
#     each level of the tree is one nested R call, and R's C stack runs out
#     after roughly a thousand of them (see the language notes in dsa/r/README.md);
#   * iterative (`preorder_iterative()`, ...): the same visit order with an
#     explicit tutorial Stack, so depth only costs heap memory.
# Every other method (size, height, level order, mirror, LCA) is iterative.
#
# Invariant: `root` is NULL exactly when the tree is empty; the structure is
# a tree (every node is reachable from the root along exactly one path).
#
# Author: Animesh Kumar Dubey

#' Turn a level-order description into a list whose NULL entries mean "no node".
#'
#' Accepts a list (JSON `null` arrives as NULL) or an atomic vector in which
#' NA marks a missing node, e.g. `c(1, NA, 2, 3)`.
#'
#' @param level_order List or vector.
#' @return A list of single numbers and NULLs.
#' @keywords internal
ds_level_order_entries <- function(level_order) {
  entries <- if (is.list(level_order)) level_order else as.list(level_order)
  lapply(entries, function(v) {
    if (is.null(v) || (length(v) == 1L && is.na(v))) return(NULL)
    if (!is.numeric(v) || length(v) != 1L) raise_value_error("level-order entries must be single numbers or NULL/NA")
    as.numeric(v)
  })
}

#' Binary tree built from a level-order list with nulls.
#'
#' Construction rule: entry 1 is the root (an empty list or a NULL root gives
#' the empty tree). Then the created nodes are taken in FIFO order and each
#' takes the next two entries as its left and right child (NULL = no child);
#' a NULL never gets children; missing trailing entries count as NULL.
#' Entries left over once no node is waiting for children must all be NULL,
#' otherwise the list is invalid (`tutorial_value_error`): such a value would
#' have no parent.
#'
#' Complexity: construction, `size`, `height`, every traversal, `mirror`,
#' `to_level_order` and `lca` O(n) time; the depth-first walks use O(h) stack
#' (recursion or explicit), `level_order` O(w) queue space (w = widest level).
#'
#' @examples
#' t <- BinaryTree$new(list(1, 2, 3, NULL, 4))   # or c(1, 2, 3, NA, 4)
#' t$preorder()        # 1 2 4 3
#' t$level_order()     # list(1, c(2, 3), 4)
#' t$lca(4, 3)         # 1
#' t$mirror(); t$to_level_order()   # list(1, 3, 2, NULL, NULL, 4)
BinaryTree <- R6::R6Class("BinaryTree",
  public = list(
    #' @description Build the tree from a level-order list. O(n).
    #' @param level_order List with NULLs, or a vector with NA, for missing nodes.
    initialize = function(level_order = list()) {
      entries <- ds_level_order_entries(level_order)
      private$root <- NULL
      n <- length(entries)
      if (n == 0L || is.null(entries[[1L]])) {
        if (any(!vapply(entries, is.null, logical(1)))) raise_value_error("level-order value has no parent")
        return(invisible(self))
      }
      private$root <- new_tree_node(entries[[1L]])
      waiting <- Queue$new()          # nodes that still have to take their children
      waiting$enqueue(private$root)
      i <- 2L                         # next unused entry (1-based)
      while (!waiting$is_empty() && i <= n) {
        node <- waiting$dequeue()
        for (side in c("left", "right")) {
          if (i <= n && !is.null(entries[[i]])) {
            child <- new_tree_node(entries[[i]])
            node[[side]] <- child
            waiting$enqueue(child)
          }
          i <- i + 1L
        }
      }
      # Nobody is waiting for children any more: what is left must be NULLs.
      if (i <= n && any(!vapply(entries[i:n], is.null, logical(1)))) {
        raise_value_error("level-order value has no parent")
      }
      invisible(self)
    },

    #' @description Number of nodes. O(n).
    #' @return An integer.
    size = function() length(self$preorder_iterative()),

    #' @description Nodes on the longest root-to-leaf path (empty 0, one node 1),
    #'   counted level by level with a Queue. O(n).
    #' @return An integer.
    height = function() length(self$level_order()),

    #' @description Recursive pre-order (node, left, right). O(n) time, O(h) R call depth.
    #' @return A numeric vector.
    preorder = function() private$walk_recursive("pre"),

    #' @description Recursive in-order (left, node, right). O(n) time, O(h) R call depth.
    #' @return A numeric vector.
    inorder = function() private$walk_recursive("in"),

    #' @description Recursive post-order (left, right, node). O(n) time, O(h) R call depth.
    #' @return A numeric vector.
    postorder = function() private$walk_recursive("post"),

    #' @description Pre-order with an explicit Stack. Push the right child
    #'   before the left one so the left subtree is popped first. O(n).
    #' @return A numeric vector, equal to `preorder()`.
    preorder_iterative = function() {
      out <- list()
      if (is.null(private$root)) return(numeric(0))
      pending <- Stack$new()
      pending$push(private$root)
      while (!pending$is_empty()) {
        node <- pending$pop()
        out[[length(out) + 1L]] <- node$value
        if (!is.null(node$right)) pending$push(node$right)
        if (!is.null(node$left)) pending$push(node$left)
      }
      unlist(out)
    },

    #' @description In-order with an explicit Stack: go left as far as
    #'   possible remembering the path, visit, then turn right. O(n).
    #' @return A numeric vector, equal to `inorder()`.
    inorder_iterative = function() {
      out <- list()
      pending <- Stack$new()
      node <- private$root
      while (!is.null(node) || !pending$is_empty()) {
        while (!is.null(node)) {
          pending$push(node)
          node <- node$left
        }
        node <- pending$pop()
        out[[length(out) + 1L]] <- node$value
        node <- node$right
      }
      if (length(out) == 0L) numeric(0) else unlist(out)
    },

    #' @description Post-order with ONE explicit Stack plus the last emitted
    #'   node: a node is emitted only once its right subtree is finished
    #'   (`last` is its right child, or it has none). Emitting it as soon as the
    #'   left side is done would put it before its right subtree. O(n).
    #' @return A numeric vector, equal to `postorder()`.
    postorder_iterative = function() {
      out <- list()
      pending <- Stack$new()
      node <- private$root
      last <- NULL
      while (!is.null(node) || !pending$is_empty()) {
        if (!is.null(node)) {
          pending$push(node)
          node <- node$left
          next
        }
        top <- pending$peek()
        if (!is.null(top$right) && !identical(last, top$right)) {
          node <- top$right                 # right subtree not done yet: go there first
        } else {
          out[[length(out) + 1L]] <- top$value
          last <- pending$pop()
        }
      }
      if (length(out) == 0L) numeric(0) else unlist(out)
    },

    #' @description Values level by level, top to bottom, each level left to
    #'   right (breadth-first with a Queue). O(n) time, O(w) space.
    #' @return A list of numeric vectors, e.g. `list(1, c(2, 3), 4)`; empty tree `list()`.
    level_order = function() {
      levels <- list()
      if (is.null(private$root)) return(levels)
      current <- Queue$new()
      current$enqueue(private$root)
      while (!current$is_empty()) {
        width <- current$size()
        values <- numeric(width)
        for (k in seq_len(width)) {        # drain exactly this level
          node <- current$dequeue()
          values[k] <- node$value
          if (!is.null(node$left)) current$enqueue(node$left)
          if (!is.null(node$right)) current$enqueue(node$right)
        }
        levels[[length(levels) + 1L]] <- values
      }
      levels
    },

    #' @description Swap the left and right child of every node, in place. O(n).
    #' @return NULL, invisibly.
    mirror = function() {
      if (is.null(private$root)) return(invisible(NULL))
      pending <- Stack$new()
      pending$push(private$root)
      while (!pending$is_empty()) {
        node <- pending$pop()
        old_left <- node$left
        node$left <- node$right
        node$right <- old_left
        if (!is.null(node$left)) pending$push(node$left)
        if (!is.null(node$right)) pending$push(node$right)
      }
      invisible(NULL)
    },

    #' @description Inverse of the constructor: breadth-first, the value of
    #'   every node and a NULL for every missing child of an existing node,
    #'   then trailing NULLs dropped. O(n).
    #' @return A list of numbers and NULLs (empty tree: `list()`).
    to_level_order = function() {
      out <- list()
      if (is.null(private$root)) return(out)
      pending <- Queue$new()
      pending$enqueue(private$root)
      while (!pending$is_empty()) {
        node <- pending$dequeue()
        if (is.null(node)) {
          out[length(out) + 1L] <- list(NULL)
          next
        }
        out[[length(out) + 1L]] <- node$value
        pending$enqueue(node$left)
        pending$enqueue(node$right)
      }
      keep <- length(out)
      while (keep > 0L && is.null(out[[keep]])) keep <- keep - 1L
      out[seq_len(keep)]
    },

    #' @description Lowest common ancestor: the deepest node that has both
    #'   values in its subtree. A node is its own ancestor, so `lca(x, x)` is
    #'   x and `lca(parent, child)` is the parent. Each value is located by its
    #'   FIRST occurrence in pre-order. Method: compare the two root-to-node
    #'   paths; the last node they share is the answer. O(n).
    #' @param a,b Values to look for.
    #' @return The ancestor's value; `tutorial_value_error` if a value is not in
    #'   the tree (returning the node that WAS found would be a wrong answer).
    lca = function(a, b) {
      path_a <- private$path_to(a)
      path_b <- private$path_to(b)
      answer <- NULL
      for (k in seq_len(min(length(path_a), length(path_b)))) {
        if (!identical(path_a[[k]], path_b[[k]])) break
        answer <- path_a[[k]]
      }
      answer$value
    }
  ),

  private = list(
    root = NULL,

    # Shared body of the three recursive traversals. `visit` is a closure
    # that calls itself once per child: the R call stack IS the stack.
    walk_recursive = function(order) {
      out <- list()
      visit <- function(node) {
        if (is.null(node)) return(invisible(NULL))
        if (order == "pre") out[[length(out) + 1L]] <<- node$value
        visit(node$left)
        if (order == "in") out[[length(out) + 1L]] <<- node$value
        visit(node$right)
        if (order == "post") out[[length(out) + 1L]] <<- node$value
        invisible(NULL)
      }
      visit(private$root)
      if (length(out) == 0L) numeric(0) else unlist(out)
    },

    # Nodes from the root to the first pre-order occurrence of `target`.
    # Iterative pre-order that records each node's depth: when a node at
    # depth d is visited, path[1..d-1] still holds its ancestors (pre-order
    # visits a parent, then its whole left subtree, which is deeper, before
    # the right child).
    path_to = function(target) {
      if (!is.numeric(target) || length(target) != 1L || is.na(target)) {
        raise_value_error("lca arguments must be single numbers")
      }
      path <- list()
      if (!is.null(private$root)) {
        pending <- Stack$new()
        pending$push(list(node = private$root, depth = 1L))
        while (!pending$is_empty()) {
          item <- pending$pop()
          path <- path[seq_len(item$depth - 1L)]
          path[[item$depth]] <- item$node
          if (item$node$value == target) return(path)
          if (!is.null(item$node$right)) pending$push(list(node = item$node$right, depth = item$depth + 1L))
          if (!is.null(item$node$left)) pending$push(list(node = item$node$left, depth = item$depth + 1L))
        }
      }
      raise_value_error(sprintf("value %s is not in the tree", format(target)))
    }
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: building from level order, the traversals, LCA and mirror.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/binarytree/binary_tree.R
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

    cat("== Binary tree ==\n")
    # NULL marks a missing child in the level-order list, as in the fixtures.
    t <- BinaryTree$new(list(1, 2, 3, NULL, 4))
    say("from level order [1, 2, 3, NULL, 4] -> size %d, height %d", t$size(), t$height())
    show("preorder", t$preorder())
    show("inorder", t$inorder())
    show("postorder", t$postorder())
    # The iterative twins use an explicit stack and must agree with recursion.
    show("postorder_iterative", t$postorder_iterative())
    show("level_order", t$level_order())
    show("lca(4, 3)", t$lca(4, 3))
    show("lca(4, 2)", t$lca(4, 2))  # a node is its own ancestor
    t$mirror()
    show("mirror() then to_level_order", t$to_level_order())
    show("empty tree height", BinaryTree$new()$height())                 # edge case
    show("lca(4, 99)", t$lca(4, 99))                                     # error path
    show("new(list(1, NULL, NULL, 4))", BinaryTree$new(list(1, NULL, NULL, 4)))  # 4 has no parent
  })
}
