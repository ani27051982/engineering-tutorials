# datastructures/balancedtree/avl_tree.R
#
# AVL tree: a binary search tree that rebalances itself with rotations so its
# height stays below 1.44 * log2(n + 2). The unbalanced BST lesson becomes a
# chain on sorted input (height n); an AVL tree never does.
#
# Each node (an environment: value, left, right, height) stores the height of
# its subtree, counted in NODES (a leaf has height 1, a missing child 0).
#   balance(n) = height(n$left) - height(n$right)
#
# Invariants (between any two public calls):
#   * BST order: left subtree < node < right subtree (duplicates rejected)
#   * every stored height is 1 + max(child heights)
#   * every node has |balance| <= 1
#
# insert and remove are RECURSIVE: the recursion unwinds from the changed
# leaf back to the root, and every node on that path is rebalanced on the
# way up. Recursion is safe here because the depth is O(log n) (about 30
# levels for a million keys), unlike in the unbalanced BST lesson.
#
# Rebalancing a node with |balance| > 1, exactly (this makes the shapes
# deterministic, so the fixtures can compare pre-order):
#   balance >  1: if balance(left)  < 0 rotate left at the left child first
#                 (LR case), then rotate right at the node (LL case)
#   balance < -1: if balance(right) > 0 rotate right at the right child
#                 first (RL case), then rotate left at the node (RR case)
# A child with balance 0 (possible only after a removal) gets a SINGLE
# rotation: a double rotation would leave the tree unbalanced.
#
# Author: Animesh Kumar Dubey

#' Create one AVL node (a leaf of height 1).
#'
#' @param value The key.
#' @return An environment with fields `value`, `left`, `right`, `height`.
#' @keywords internal
ds_new_avl_node <- function(value) {
  node <- new.env(parent = emptyenv())
  node$value <- value
  node$left <- NULL
  node$right <- NULL
  node$height <- 1L
  node
}

#' Height stored in an AVL node; a missing node (NULL) has height 0.
#'
#' @param node An AVL node or NULL.
#' @return An integer.
#' @keywords internal
ds_avl_height <- function(node) if (is.null(node)) 0L else node$height

#' Self-balancing AVL search tree of distinct numbers.
#'
#' Complexity: `insert`, `remove`, `contains`, `min`, `max` O(log n) (at most
#' two rotations per level, each O(1)); `size`, `height` O(1); `inorder`,
#' `preorder`, `validate` O(n).
#'
#' @examples
#' t <- AvlTree$new()
#' for (x in 1:7) t$insert(x)   # sorted input: a BST would be a chain of 7
#' t$height()                   # 3
#' t$preorder()                 # 4 2 1 3 6 5 7
#' t$validate()                 # TRUE
AvlTree <- R6::R6Class("AvlTree",
  public = list(
    #' @description Create an empty tree.
    initialize = function() {
      private$root <- NULL
      private$count <- 0L
    },

    #' @description Insert `x` unless present, rebalancing on the way back up. O(log n).
    #' @param x A single number.
    #' @return TRUE if added, FALSE if `x` was already present.
    insert = function(x) {
      x <- ds_balanced_check_key(x)
      added <- FALSE
      insert_below <- function(node) {
        if (is.null(node)) {
          added <<- TRUE
          return(ds_new_avl_node(x))
        }
        if (x == node$value) return(node)          # duplicate: nothing changes
        if (x < node$value) node$left <- insert_below(node$left) else node$right <- insert_below(node$right)
        private$rebalance(node)
      }
      private$root <- insert_below(private$root)
      if (added) private$count <- private$count + 1L
      added
    },

    #' @description Remove `x` if present, rebalancing on the way back up. A
    #'   node with two children takes its in-order SUCCESSOR's value (the
    #'   minimum of its right subtree), and the successor is then removed from
    #'   the right subtree, as in the BST lesson. O(log n).
    #' @param x A single number.
    #' @return TRUE if removed, FALSE if `x` was absent.
    remove = function(x) {
      x <- ds_balanced_check_key(x)
      removed <- FALSE
      remove_below <- function(node, key) {
        if (is.null(node)) return(NULL)
        if (key < node$value) {
          node$left <- remove_below(node$left, key)
        } else if (key > node$value) {
          node$right <- remove_below(node$right, key)
        } else {
          removed <<- TRUE
          if (is.null(node$left)) return(node$right)    # 0 or 1 child: splice it out
          if (is.null(node$right)) return(node$left)
          successor <- node$right
          while (!is.null(successor$left)) successor <- successor$left
          node$value <- successor$value
          node$right <- remove_below(node$right, successor$value)
        }
        private$rebalance(node)
      }
      private$root <- remove_below(private$root, x)
      if (removed) private$count <- private$count - 1L
      removed
    },

    #' @description Whether `x` is stored. O(log n).
    #' @param x A single number.
    #' @return TRUE or FALSE.
    contains = function(x) {
      x <- ds_balanced_check_key(x)
      node <- private$root
      while (!is.null(node)) {
        if (x == node$value) return(TRUE)
        node <- if (x < node$value) node$left else node$right
      }
      FALSE
    },

    #' @description Number of keys. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Nodes on the longest root-to-leaf path (empty 0). O(1): the root stores it.
    #' @return An integer.
    height = function() ds_avl_height(private$root),

    #' @description Smallest key. O(log n).
    #' @return A number; `tutorial_empty_error` when empty.
    min = function() {
      if (is.null(private$root)) raise_empty_error("min")
      node <- private$root
      while (!is.null(node$left)) node <- node$left
      node$value
    },

    #' @description Largest key. O(log n).
    #' @return A number; `tutorial_empty_error` when empty.
    max = function() {
      if (is.null(private$root)) raise_empty_error("max")
      node <- private$root
      while (!is.null(node$right)) node <- node$right
      node$value
    },

    #' @description Keys in ascending order. O(n).
    #' @return A numeric vector.
    inorder = function() ds_balanced_inorder(private$root, is.null, private$count),

    #' @description Keys in pre-order (node, left, right); it pins down the exact shape. O(n).
    #' @return A numeric vector.
    preorder = function() {
      as.numeric(unlist(ds_balanced_preorder(private$root, is.null, function(node) node$value)))
    },

    #' @description Check every AVL invariant: strict BST order, every stored
    #'   height correct, every |balance| <= 1, and the node count equal to
    #'   `size()`. Always TRUE for a correct implementation; tests call it after
    #'   every change. O(n).
    #' @return TRUE or FALSE.
    validate = function() {
      # Returns c(ok, height, size) for the subtree, with keys required to lie in (lo, hi).
      check <- function(node, lo, hi) {
        if (is.null(node)) return(c(1, 0, 0))
        if (node$value <= lo || node$value >= hi) return(c(0, 0, 0))
        l <- check(node$left, lo, node$value)
        r <- check(node$right, node$value, hi)
        h <- 1 + max(l[2], r[2])
        ok <- l[1] == 1 && r[1] == 1 && abs(l[2] - r[2]) <= 1 && node$height == h
        c(as.numeric(ok), h, 1 + l[3] + r[3])
      }
      result <- check(private$root, -Inf, Inf)
      result[1] == 1 && result[3] == private$count
    }
  ),

  private = list(
    root = NULL,
    count = 0L,

    update_height = function(node) {
      node$height <- 1L + max(ds_avl_height(node$left), ds_avl_height(node$right))
    },

    balance = function(node) ds_avl_height(node$left) - ds_avl_height(node$right),

    #     y            x
    #    / \          / \
    #   x   C  -->   A   y
    #  / \              / \
    # A   B            B   C
    # The heights of y (now lower) and then x must be recomputed, in that
    # order: x's new height depends on y's.
    rotate_right = function(y) {
      x <- y$left
      y$left <- x$right
      x$right <- y
      private$update_height(y)
      private$update_height(x)
      x
    },

    # Mirror image of rotate_right.
    rotate_left = function(x) {
      y <- x$right
      x$right <- y$left
      y$left <- x
      private$update_height(x)
      private$update_height(y)
      y
    },

    # Recompute the node's height and fix |balance| > 1; returns the root of
    # the (possibly rotated) subtree, which the caller links back in.
    rebalance = function(node) {
      private$update_height(node)
      b <- private$balance(node)
      if (b > 1) {
        if (private$balance(node$left) < 0) node$left <- private$rotate_left(node$left)   # LR
        return(private$rotate_right(node))                                                # LL
      }
      if (b < -1) {
        if (private$balance(node$right) > 0) node$right <- private$rotate_right(node$right) # RL
        return(private$rotate_left(node))                                                   # RR
      }
      node
    }
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: sorted inserts stay balanced in an AVL tree and a red-black tree.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/balancedtree/avl_tree.R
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

    cat("== Balanced trees (AVL and red-black) ==\n")
    avl <- AvlTree$new()
    for (x in 1:7) avl$insert(x)
    # Sorted input would give a plain BST of height 7; rotations keep it at 3.
    say("AVL insert 1..7 -> preorder %s, height %d", fmt(avl$preorder()), avl$height())
    show("AVL insert(4) again (duplicate)", avl$insert(4))
    show("AVL remove(4)", avl$remove(4))
    say("AVL after remove -> inorder %s, preorder %s, valid %s",
        fmt(avl$inorder()), fmt(avl$preorder()), avl$validate())
    say("AVL min/max -> %s / %s", fmt(avl$min()), fmt(avl$max()))

    rb <- RedBlackTree$new()
    colors <- function() paste(vapply(rb$preorder_colors(), function(p) paste0(p[[1]], p[[2]]), ""), collapse = " ")
    for (x in 1:3) rb$insert(x)
    # Inserting 3 under red 2 is a red-red violation, fixed by one rotation.
    say("RB insert 1..3 -> preorder with colours %s", colors())
    for (x in 4:7) rb$insert(x)
    say("RB insert 4..7 -> %s, height %d, black height %d, valid %s",
        colors(), rb$height(), rb$black_height(), rb$validate())
    show("RB contains(5)", rb$contains(5))
    show("RB remove(9) (absent)", rb$remove(9))
    show("empty AVL min()", AvlTree$new()$min())  # error path
    show("AVL insert(\"x\")", avl$insert("x"))      # error path: keys are numbers
  })
}
