# datastructures/graph/adjacency_matrix_graph.R
#
# Simple unweighted graph stored as an ADJACENCY MATRIX: an n x n logical
# matrix where cell [u, v] is TRUE when the edge u -> v exists. Space O(V^2)
# whatever the number of edges, but `has_edge` is a single cell read. Good
# for small or dense graphs (and for algorithms such as Floyd-Warshall that
# read every pair anyway).
#
# Representation: `cells` is a base R logical matrix; vertex u is row/column
# u + 1. An UNDIRECTED edge sets both [u, v] and [v, u], so the matrix is
# symmetric, and is counted once.
#
# Invariants: the diagonal is all FALSE (no self-loops); for an undirected
# graph cells == t(cells); edge_count equals the number of TRUE cells
# (directed) or half of it (undirected).
#
# Author: Animesh Kumar Dubey

#' Graph on vertices 0..n-1 stored as an adjacency matrix (same interface as AdjacencyListGraph).
#'
#' Complexity: `add_edge`, `remove_edge`, `has_edge` O(1); `neighbors`,
#' `degree`, `in_degree` O(V); `edges` O(V^2); `vertex_count`,
#' `edge_count` O(1); space O(V^2).
#'
#' @examples
#' g <- AdjacencyMatrixGraph$new(3, directed = TRUE)
#' g$add_edge(0, 1); g$add_edge(2, 1)
#' g$in_degree(1)     # 2
#' g$has_edge(1, 0)   # FALSE: directed
AdjacencyMatrixGraph <- R6::R6Class("AdjacencyMatrixGraph",
  public = list(
    #' @description Create a graph with vertices 0..n-1 and no edges. O(V^2).
    #' @param n Number of vertices (non-negative whole number).
    #' @param directed TRUE for a directed graph.
    initialize = function(n, directed) {
      private$n <- ds_graph_check_args(n, directed)
      private$directed <- directed
      private$cells <- matrix(FALSE, nrow = private$n, ncol = private$n)
      private$m <- 0L
    },

    #' @description Add the edge u -> v (and v -> u when undirected). O(1).
    #' @param u,v Vertices in `[0, n - 1]`, different from each other.
    #' @return TRUE if added, FALSE if it already existed;
    #'   `tutorial_index_error` out of range, `tutorial_value_error` for a self-loop.
    add_edge = function(u, v) {
      uv <- ds_graph_check_new_edge(u, v, private$n)
      if (private$cells[uv[1] + 1L, uv[2] + 1L]) return(FALSE)
      private$set_cell(uv[1], uv[2], TRUE)
      private$m <- private$m + 1L
      TRUE
    },

    #' @description Remove the edge u -> v (both cells when undirected). O(1).
    #' @param u,v Vertices in `[0, n - 1]`.
    #' @return TRUE if removed, FALSE if absent; `tutorial_index_error` out of range.
    remove_edge = function(u, v) {
      u <- ds_graph_check_vertex(u, private$n)
      v <- ds_graph_check_vertex(v, private$n)
      if (!private$cells[u + 1L, v + 1L]) return(FALSE)
      private$set_cell(u, v, FALSE)
      private$m <- private$m - 1L
      TRUE
    },

    #' @description Whether the edge u -> v exists. O(1).
    #' @param u,v Vertices in `[0, n - 1]`.
    #' @return TRUE or FALSE; `tutorial_index_error` out of range.
    has_edge = function(u, v) {
      u <- ds_graph_check_vertex(u, private$n)
      v <- ds_graph_check_vertex(v, private$n)
      private$cells[u + 1L, v + 1L]
    },

    #' @description Neighbours of u (out-neighbours when directed), ascending:
    #'   the TRUE cells of row u, which a scan meets in column order. O(V).
    #' @param u A vertex in `[0, n - 1]`.
    #' @return An integer vector; `tutorial_index_error` out of range.
    neighbors = function(u) {
      u <- ds_graph_check_vertex(u, private$n)
      which(private$cells[u + 1L, ]) - 1L
    },

    #' @description Number of neighbours (out-degree when directed): TRUE cells in row u. O(V).
    #' @param u A vertex in `[0, n - 1]`.
    #' @return An integer; `tutorial_index_error` out of range.
    degree = function(u) {
      u <- ds_graph_check_vertex(u, private$n)
      sum(private$cells[u + 1L, ])
    },

    #' @description Number of edges INTO u: TRUE cells in column u. O(V).
    #' @param u A vertex in `[0, n - 1]`.
    #' @return An integer; `tutorial_index_error` out of range.
    in_degree = function(u) {
      u <- ds_graph_check_vertex(u, private$n)
      sum(private$cells[, u + 1L])
    },

    #' @description Every edge as `c(u, v)`, sorted lexicographically; an
    #'   undirected edge is listed once, with u < v. O(V^2).
    #' @return A list of integer pairs.
    edges = function() {
      found <- which(private$cells, arr.ind = TRUE)   # rows/columns of the TRUE cells
      from <- as.integer(found[, 1]) - 1L
      to <- as.integer(found[, 2]) - 1L
      if (!private$directed) {
        keep <- from < to
        from <- from[keep]
        to <- to[keep]
      }
      if (length(from) == 0L) return(list())
      ds_graph_sorted_edges(from, to)
    },

    #' @description Number of vertices. O(1).
    #' @return An integer.
    vertex_count = function() private$n,

    #' @description Number of edges (an undirected edge counts once). O(1).
    #' @return An integer.
    edge_count = function() private$m
  ),

  private = list(
    n = 0L,
    directed = FALSE,
    cells = NULL,
    m = 0L,

    # Write cell [u, v] (and [v, u] when undirected) without copying the
    # matrix (detach, modify, re-attach).
    set_cell = function(u, v, value) {
      cells <- private$cells
      private$cells <- NULL
      cells[u + 1L, v + 1L] <- value
      if (!private$directed) cells[v + 1L, u + 1L] <- value
      private$cells <- cells
    }
  )
)
