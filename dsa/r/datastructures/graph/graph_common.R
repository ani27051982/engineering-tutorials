# datastructures/graph/graph_common.R
#
# Argument checks shared by AdjacencyListGraph and AdjacencyMatrixGraph,
# which offer the same interface. Functions only, so the order in which the
# files of this folder are loaded does not matter.
#
# Author: Animesh Kumar Dubey

#' Check a vertex id: a single whole number in `[0, n - 1]`.
#'
#' @param u Candidate vertex.
#' @param n Number of vertices.
#' @return `u` as an integer; `tutorial_index_error` when out of range,
#'   `tutorial_value_error` when not a whole number.
ds_graph_check_vertex <- function(u, n) check_index(u, n)

#' Check the arguments of a graph constructor.
#'
#' @param n Number of vertices (a non-negative whole number).
#' @param directed TRUE or FALSE.
#' @return `n` as an integer; `tutorial_value_error` otherwise.
ds_graph_check_args <- function(n, directed) {
  n <- as_whole_count(n, "n")
  if (!is.logical(directed) || length(directed) != 1L || is.na(directed)) {
    raise_value_error("directed must be TRUE or FALSE")
  }
  as.integer(n)
}

#' Check the endpoints of a new edge: both in range and not a self-loop.
#'
#' The graphs are SIMPLE: an adjacency matrix has one cell per ordered pair,
#' so it cannot hold a parallel edge or tell a self-loop of an undirected
#' graph apart; both representations refuse them so they stay interchangeable.
#'
#' @param u,v Endpoints.
#' @param n Number of vertices.
#' @return `c(u, v)` as integers.
ds_graph_check_new_edge <- function(u, v, n) {
  u <- ds_graph_check_vertex(u, n)
  v <- ds_graph_check_vertex(v, n)
  if (u == v) raise_value_error(sprintf("self-loop %d -> %d is not allowed", u, v))
  c(u, v)
}

#' Sort edges `[u, v]` lexicographically and return them as a list of pairs.
#'
#' @param from,to Integer vectors of endpoints (same length).
#' @return A list of `c(u, v)` integer pairs.
ds_graph_sorted_edges <- function(from, to) {
  ord <- order(from, to, method = "radix")
  lapply(ord, function(k) c(from[[k]], to[[k]]))
}
