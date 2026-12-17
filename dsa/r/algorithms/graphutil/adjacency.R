# algorithms/graphutil/adjacency.R
#
# Support code for the graph algorithm lessons (not a lesson itself).
#
# Every graph algorithm in this folder takes PLAIN inputs, the same in all
# six languages:
#   * n         number of vertices; vertices are the whole numbers 0..n-1
#   * edges     a list of c(u, v) or c(u, v, w) (a list of lists, as read from
#               the JSON fixtures, works too); w defaults to 1
#   * directed  TRUE for one-way edges, FALSE for two-way edges
#   * source    a start vertex, where the algorithm needs one
# and turns them into adjacency lists with `graphutil_adjacency()`.
#
# Every global defined under algorithms/graphutil/ starts with `graphutil_`
# (or `GraphMinHeap`), because all lesson files share the global environment
# and a later file with the same name would silently replace this one.
#
# Invariants of the returned adjacency:
#   * targets[[u + 1]] and weights[[u + 1]] have the same length and list
#     u's outgoing edges in EDGE INSERTION ORDER (this order decides the
#     BFS and DFS visit order, so every language must keep it)
#   * an undirected edge {u, v} is appended to u's list AND to v's list at
#     the moment it is read, so the two lists interleave exactly as the
#     edges arrive
#   * vertex u lives at list position u + 1 (R is 1-based, the API is 0-based)
#
# Author: Animesh Kumar Dubey

#' Check a vertex count.
#'
#' @param n Candidate number of vertices.
#' @return `n` as an integer; `tutorial_value_error` otherwise.
graphutil_check_vertex_count <- function(n) {
  if (!is.numeric(n) || length(n) != 1L || is.na(n) || n < 0 || n != floor(n)) {
    raise_value_error("n must be a non-negative whole number")
  }
  as.integer(n)
}

#' Check that `u` is a vertex of a graph with `n` vertices.
#'
#' @param u Candidate vertex id (0-based).
#' @param n Number of vertices.
#' @return `u` as an integer; `tutorial_index_error` when outside `[0, n - 1]`.
graphutil_check_vertex <- function(u, n) {
  if (!is.numeric(u) || length(u) != 1L || is.na(u) || u != floor(u) || u < 0 || u >= n) {
    raise_index_error(u, n)
  }
  as.integer(u)
}

#' Build adjacency lists from a vertex count and an edge list.
#'
#' O(V + E) time and space. Each edge is checked: both endpoints must be
#' vertices (`tutorial_index_error`), and a weight, if given, a single
#' number (`tutorial_value_error`).
#'
#' @param n Number of vertices (vertices are 0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`; NULL or `list()` for none.
#' @param directed TRUE for one-way edges.
#' @return A list with `n` (integer), `directed` (logical), `targets` (list
#'   of integer vectors) and `weights` (list of numeric vectors), both
#'   indexed by vertex + 1.
#' @examples
#' adj <- graphutil_adjacency(3, list(c(0, 2), c(0, 1)), directed = FALSE)
#' graphutil_neighbors(adj, 0)  # 2 1
graphutil_adjacency <- function(n, edges, directed) {
  n <- graphutil_check_vertex_count(n)
  if (!is.logical(directed) || length(directed) != 1L || is.na(directed)) {
    raise_value_error("directed must be TRUE or FALSE")
  }
  if (!is.null(edges) && !is.list(edges)) raise_value_error("edges must be a list of c(u, v) or c(u, v, w)")
  # Working on local lists (refcount 1) lets R append in place; growing a
  # list stored in an R6 field or an outer environment would copy it.
  targets <- replicate(n, integer(0), simplify = FALSE)
  weights <- replicate(n, numeric(0), simplify = FALSE)
  for (edge in edges) {
    e <- unlist(edge)
    if (!is.numeric(e) || !(length(e) %in% c(2L, 3L))) {
      raise_value_error("each edge must be c(u, v) or c(u, v, w)")
    }
    u <- graphutil_check_vertex(e[[1]], n)
    v <- graphutil_check_vertex(e[[2]], n)
    w <- if (length(e) == 3L) e[[3]] else 1
    if (is.na(w)) raise_value_error("edge weight must be a number")
    targets[[u + 1L]] <- c(targets[[u + 1L]], v)
    weights[[u + 1L]] <- c(weights[[u + 1L]], w)
    if (!directed) {
      targets[[v + 1L]] <- c(targets[[v + 1L]], u)
      weights[[v + 1L]] <- c(weights[[v + 1L]], w)
    }
  }
  list(n = n, directed = directed, targets = targets, weights = weights)
}

#' Out-neighbours of a vertex, in edge insertion order.
#'
#' @param adj Result of `graphutil_adjacency()`.
#' @param u Vertex id (0-based).
#' @return Integer vector of 0-based vertex ids.
graphutil_neighbors <- function(adj, u) {
  u <- graphutil_check_vertex(u, adj$n)
  adj$targets[[u + 1L]]
}
