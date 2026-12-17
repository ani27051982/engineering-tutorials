# datastructures/balancedtree/red_black_tree.R
#
# Red-black tree following CLRS ("Introduction to Algorithms", 3rd/4th ed.)
# RB-INSERT + RB-INSERT-FIXUP and RB-DELETE + RB-DELETE-FIXUP literally.
# (Left-leaning red-black trees build different shapes and are NOT used.)
#
# Every node is red or black. The red-black properties:
#   1. the root is black
#   2. a red node has no red child
#   3. every path from a node down to a leaf passes the same number of black
#      nodes (its BLACK HEIGHT)
# Together they keep the longest path at most twice the shortest, so the
# height is at most 2 * log2(n + 1). The tree rebalances less strictly than
# AVL (fewer rotations per update, slightly taller).
#
# Nodes are environments with value, color ("R"/"B"), left, right, parent.
# As in CLRS, ONE black sentinel `nil` stands for every missing child and for
# the root's parent. The delete fix-up relies on it: when the removed node's
# replacement x is "nothing", x is the sentinel and x$parent was set by the
# transplant, so the fix-up can still find x's sibling. Comparisons of nodes
# use identical(), which for environments means "the same node".
#
# Author: Animesh Kumar Dubey

#' Create one red-black node whose links all point to the sentinel.
#'
#' @param value The key (NULL for the sentinel).
#' @param color "R" or "B".
#' @param nil The tree's sentinel (NULL while creating the sentinel itself).
#' @return An environment with fields `value`, `color`, `left`, `right`, `parent`.
#' @keywords internal
ds_new_rb_node <- function(value, color, nil) {
  node <- new.env(parent = emptyenv())
  node$value <- value
  node$color <- color
  node$left <- nil
  node$right <- nil
  node$parent <- nil
  node
}

#' Red-black search tree of distinct numbers (CLRS).
#'
#' Complexity: `insert`, `remove`, `contains`, `min`, `max` O(log n) (at most
#' 2 rotations per insert, 3 per delete); `size` O(1); `black_height`
#' O(log n); `height`, `inorder`, `preorder_colors`, `validate` O(n).
#'
#' @examples
#' t <- RedBlackTree$new()
#' for (x in 1:3) t$insert(x)
#' t$preorder_colors()   # list(list(2, "B"), list(1, "R"), list(3, "R"))
#' t$black_height()      # 1
RedBlackTree <- R6::R6Class("RedBlackTree",
  public = list(
    #' @description Create an empty tree (just the sentinel).
    initialize = function() {
      nil <- ds_new_rb_node(NULL, "B", NULL)
      nil$left <- nil
      nil$right <- nil
      nil$parent <- nil
      private$nil <- nil
      private$root <- nil
      private$count <- 0L
    },

    #' @description RB-INSERT: insert as a red leaf, then RB-INSERT-FIXUP. O(log n).
    #' @param x A single number.
    #' @return TRUE if added, FALSE if `x` was already present.
    insert = function(x) {
      x <- ds_balanced_check_key(x)
      nil <- private$nil
      parent <- nil
      node <- private$root
      while (!identical(node, nil)) {
        if (x == node$value) return(FALSE)
        parent <- node
        node <- if (x < node$value) node$left else node$right
      }
      z <- ds_new_rb_node(x, "R", nil)
      z$parent <- parent
      if (identical(parent, nil)) {
        private$root <- z
      } else if (x < parent$value) {
        parent$left <- z
      } else {
        parent$right <- z
      }
      private$insert_fixup(z)
      private$count <- private$count + 1L
      TRUE
    },

    #' @description RB-DELETE: remove `x` if present, then RB-DELETE-FIXUP if a
    #'   black node left its position. A node with two children is replaced
    #'   by its in-order SUCCESSOR, which takes over its colour. O(log n).
    #' @param x A single number.
    #' @return TRUE if removed, FALSE if `x` was absent.
    remove = function(x) {
      x <- ds_balanced_check_key(x)
      nil <- private$nil
      z <- private$find(x)
      if (is.null(z)) return(FALSE)
      y <- z
      y_original_color <- y$color
      if (identical(z$left, nil)) {
        moved <- z$right
        private$transplant(z, z$right)
      } else if (identical(z$right, nil)) {
        moved <- z$left
        private$transplant(z, z$left)
      } else {
        y <- private$minimum(z$right)     # in-order successor
        y_original_color <- y$color
        moved <- y$right
        if (identical(y$parent, z)) {
          moved$parent <- y               # also when `moved` is the sentinel
        } else {
          private$transplant(y, y$right)
          y$right <- z$right
          y$right$parent <- y
        }
        private$transplant(z, y)
        y$left <- z$left
        y$left$parent <- y
        y$color <- z$color
      }
      # Removing a red node changes no black height; removing a black one
      # leaves `moved` one black short, which the fix-up repairs.
      if (y_original_color == "B") private$delete_fixup(moved)
      private$count <- private$count - 1L
      TRUE
    },

    #' @description Whether `x` is stored. O(log n).
    #' @param x A single number.
    #' @return TRUE or FALSE.
    contains = function(x) !is.null(private$find(ds_balanced_check_key(x))),

    #' @description Number of keys. O(1).
    #' @return An integer.
    size = function() private$count,

    #' @description Nodes on the longest root-to-leaf path (sentinels not counted; empty 0). O(n).
    #' @return An integer.
    height = function() {
      nil <- private$nil
      depth_of <- function(node) {
        if (identical(node, nil)) return(0L)
        1L + max(depth_of(node$left), depth_of(node$right))
      }
      depth_of(private$root)   # recursion depth <= 2 log2(n + 1)
    },

    #' @description Black nodes on any path from the root down to a nil leaf,
    #'   root included, nil excluded (empty 0, one node 1). Property 3 makes
    #'   every path give the same count, so following left links is enough. O(log n).
    #' @return An integer.
    black_height = function() {
      node <- private$root
      bh <- 0L
      while (!identical(node, private$nil)) {
        if (node$color == "B") bh <- bh + 1L
        node <- node$left
      }
      bh
    },

    #' @description Smallest key. O(log n).
    #' @return A number; `tutorial_empty_error` when empty.
    min = function() {
      if (identical(private$root, private$nil)) raise_empty_error("min")
      private$minimum(private$root)$value
    },

    #' @description Largest key. O(log n).
    #' @return A number; `tutorial_empty_error` when empty.
    max = function() {
      if (identical(private$root, private$nil)) raise_empty_error("max")
      node <- private$root
      while (!identical(node$right, private$nil)) node <- node$right
      node$value
    },

    #' @description Keys in ascending order. O(n).
    #' @return A numeric vector.
    inorder = function() ds_balanced_inorder(private$root, private$is_nil, private$count),

    #' @description Pre-order with colours: the exact shape and colouring. O(n).
    #' @return A list of `list(value, "R" or "B")`.
    preorder_colors = function() {
      ds_balanced_preorder(private$root, private$is_nil, function(node) list(node$value, node$color))
    },

    #' @description Check every red-black invariant: black root, no red node
    #'   with a red child, equal black height on every path, strict BST order,
    #'   consistent parent links, and the node count equal to `size()`. O(n).
    #' @return TRUE or FALSE.
    validate = function() {
      nil <- private$nil
      # Returns c(ok, black height, size) for the subtree, keys in (lo, hi).
      check <- function(node, lo, hi) {
        if (identical(node, nil)) return(c(1, 0, 0))
        if (node$value <= lo || node$value >= hi) return(c(0, 0, 0))
        if (!(node$color %in% c("R", "B"))) return(c(0, 0, 0))
        if (node$color == "R" && (node$left$color == "R" || node$right$color == "R")) return(c(0, 0, 0))
        for (child in list(node$left, node$right)) {
          if (!identical(child, nil) && !identical(child$parent, node)) return(c(0, 0, 0))
        }
        l <- check(node$left, lo, node$value)
        r <- check(node$right, node$value, hi)
        ok <- l[1] == 1 && r[1] == 1 && l[2] == r[2]
        c(as.numeric(ok), l[2] + (node$color == "B"), 1 + l[3] + r[3])
      }
      if (private$root$color != "B") return(FALSE)
      if (!identical(private$root, nil) && !identical(private$root$parent, nil)) return(FALSE)
      result <- check(private$root, -Inf, Inf)
      result[1] == 1 && result[3] == private$count
    }
  ),

  private = list(
    nil = NULL,
    root = NULL,
    count = 0L,

    is_nil = function(node) identical(node, private$nil),

    # Node holding x, or NULL.
    find = function(x) {
      node <- private$root
      while (!identical(node, private$nil)) {
        if (x == node$value) return(node)
        node <- if (x < node$value) node$left else node$right
      }
      NULL
    },

    minimum = function(node) {
      while (!identical(node$left, private$nil)) node <- node$left
      node
    },

    # CLRS LEFT-ROTATE: x's right child y takes x's place; x becomes y's left child.
    left_rotate = function(x) {
      nil <- private$nil
      y <- x$right
      x$right <- y$left
      if (!identical(y$left, nil)) y$left$parent <- x
      y$parent <- x$parent
      if (identical(x$parent, nil)) {
        private$root <- y
      } else if (identical(x, x$parent$left)) {
        x$parent$left <- y
      } else {
        x$parent$right <- y
      }
      y$left <- x
      x$parent <- y
    },

    # CLRS RIGHT-ROTATE: the mirror image.
    right_rotate = function(x) {
      nil <- private$nil
      y <- x$left
      x$left <- y$right
      if (!identical(y$right, nil)) y$right$parent <- x
      y$parent <- x$parent
      if (identical(x$parent, nil)) {
        private$root <- y
      } else if (identical(x, x$parent$right)) {
        x$parent$right <- y
      } else {
        x$parent$left <- y
      }
      y$right <- x
      x$parent <- y
    },

    # RB-INSERT-FIXUP. z is red; the only possible violation is a red parent.
    #   case 1, uncle red: recolour parent and uncle black, grandparent red, move z up two levels
    #   case 2, uncle black and z an inner child: rotate at the parent (turns it into case 3)
    #   case 3, uncle black and z an outer child: recolour, rotate at the grandparent; done
    insert_fixup = function(z) {
      while (z$parent$color == "R") {
        grand <- z$parent$parent
        if (identical(z$parent, grand$left)) {
          uncle <- grand$right
          if (uncle$color == "R") {                     # case 1
            z$parent$color <- "B"
            uncle$color <- "B"
            grand$color <- "R"
            z <- grand
          } else {
            if (identical(z, z$parent$right)) {         # case 2
              z <- z$parent
              private$left_rotate(z)
            }
            z$parent$color <- "B"                       # case 3
            z$parent$parent$color <- "R"
            private$right_rotate(z$parent$parent)
          }
        } else {                                        # mirror image
          uncle <- grand$left
          if (uncle$color == "R") {
            z$parent$color <- "B"
            uncle$color <- "B"
            grand$color <- "R"
            z <- grand
          } else {
            if (identical(z, z$parent$left)) {
              z <- z$parent
              private$right_rotate(z)
            }
            z$parent$color <- "B"
            z$parent$parent$color <- "R"
            private$left_rotate(z$parent$parent)
          }
        }
      }
      # Case 1 can colour the root red; this line restores property 1.
      private$root$color <- "B"
    },

    # CLRS RB-TRANSPLANT: put v where u was. v$parent is set even when v is
    # the sentinel, on purpose: RB-DELETE-FIXUP reads it.
    transplant = function(u, v) {
      if (identical(u$parent, private$nil)) {
        private$root <- v
      } else if (identical(u, u$parent$left)) {
        u$parent$left <- v
      } else {
        u$parent$right <- v
      }
      v$parent <- u$parent
    },

    # RB-DELETE-FIXUP. x carries an "extra black". With w = x's sibling:
    #   case 1, w red: recolour and rotate so the sibling becomes black
    #   case 2, w black with two black children: recolour w red, move the extra black up
    #   case 3, w black, near child red, far child black: rotate at w (turns it into case 4)
    #   case 4, w black, far child red: recolour, rotate at the parent; done
    delete_fixup = function(x) {
      while (!identical(x, private$root) && x$color == "B") {
        if (identical(x, x$parent$left)) {
          w <- x$parent$right
          if (w$color == "R") {                                   # case 1
            w$color <- "B"
            x$parent$color <- "R"
            private$left_rotate(x$parent)
            w <- x$parent$right
          }
          if (w$left$color == "B" && w$right$color == "B") {      # case 2
            w$color <- "R"
            x <- x$parent
          } else {
            if (w$right$color == "B") {                           # case 3
              w$left$color <- "B"
              w$color <- "R"
              private$right_rotate(w)
              w <- x$parent$right
            }
            w$color <- x$parent$color                             # case 4
            x$parent$color <- "B"
            w$right$color <- "B"
            private$left_rotate(x$parent)
            x <- private$root
          }
        } else {                                                  # mirror image
          w <- x$parent$left
          if (w$color == "R") {
            w$color <- "B"
            x$parent$color <- "R"
            private$right_rotate(x$parent)
            w <- x$parent$left
          }
          if (w$right$color == "B" && w$left$color == "B") {
            w$color <- "R"
            x <- x$parent
          } else {
            if (w$left$color == "B") {
              w$right$color <- "B"
              w$color <- "R"
              private$left_rotate(w)
              w <- x$parent$left
            }
            w$color <- x$parent$color
            x$parent$color <- "B"
            w$left$color <- "B"
            private$right_rotate(x$parent)
            x <- private$root
          }
        }
      }
      x$color <- "B"
    }
  )
)
