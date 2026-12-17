# datastructures/balancedtree/balanced_tree_walks.R
#
# Iterative in-order and pre-order walks shared by AvlTree and RedBlackTree.
# Both trees use environments with `left`, `right` and `value` fields; they
# differ in how a missing child looks (NULL for AVL, the black sentinel `nil`
# for red-black), so the caller passes an `is_leaf` test.
#
# A balanced tree is only O(log n) deep, so recursion would be safe here;
# the walks are iterative anyway so they look the same as in the BST lesson.
#
# Author: Animesh Kumar Dubey

#' In-order values (left, node, right) of a binary tree. O(n).
#'
#' @param root The root node.
#' @param is_leaf Function telling whether a link is "no node" (NULL or a sentinel).
#' @param n Number of nodes (used to pre-size the result).
#' @return A numeric vector: ascending order for a search tree.
ds_balanced_inorder <- function(root, is_leaf, n) {
  out <- numeric(n)
  k <- 0L
  pending <- Stack$new()
  node <- root
  while (!is_leaf(node) || !pending$is_empty()) {
    while (!is_leaf(node)) {
      pending$push(node)
      node <- node$left
    }
    node <- pending$pop()
    k <- k + 1L
    out[k] <- node$value
    node <- node$right
  }
  out
}

#' Pre-order nodes (node, left, right) of a binary tree, mapped through `visit`. O(n).
#'
#' Pre-order determines the exact shape of a search tree, which is why the
#' fixtures use it after rotations.
#'
#' @param root The root node.
#' @param is_leaf Function telling whether a link is "no node".
#' @param visit Function turning a node into the value to report.
#' @return A list with one `visit(node)` per node.
ds_balanced_preorder <- function(root, is_leaf, visit) {
  out <- list()
  if (is_leaf(root)) return(out)
  pending <- Stack$new()
  pending$push(root)
  while (!pending$is_empty()) {
    node <- pending$pop()
    out[[length(out) + 1L]] <- visit(node)
    if (!is_leaf(node$right)) pending$push(node$right)
    if (!is_leaf(node$left)) pending$push(node$left)
  }
  out
}

#' Check that a balanced-tree key is a single number.
#'
#' @param x Candidate key.
#' @return `x` as a double; `tutorial_value_error` otherwise.
ds_balanced_check_key <- function(x) {
  if (!is.numeric(x) || length(x) != 1L || is.na(x)) raise_value_error("keys must be single numbers")
  as.numeric(x)
}
