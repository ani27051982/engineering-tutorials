# algorithms/graphtraversal/cycledetection/has_cycle.R
#
# Cycle detection in a directed or undirected multigraph by depth-first search.
#
# Inputs are plain values (n, edges, directed); the adjacency lists come from
# algorithms/graphutil/adjacency.R and keep edge insertion order. The DFS is
# iterative (explicit frames, as in ../dfs/dfs.R) because R allows only a few
# thousand nested calls.
#
# Author: Animesh Kumar Dubey

#' Does the graph contain a cycle?
#'
#' **Directed** (three colours): WHITE = not visited, GREY = on the current DFS
#' path, BLACK = finished. An edge to a GREY vertex goes back up the current
#' path, so it closes a cycle (a self-loop is the shortest case). An edge to a
#' BLACK vertex does not: that vertex's whole subtree is finished and cycle
#' free (the diamond 0->1->3, 0->2->3 is acyclic). A plain "visited" flag
#' cannot tell these two apart. DFS is started from every white vertex
#' 0..n-1, so cycles unreachable from vertex 0 are found too.
#'
#' **Undirected** (multigraph): every edge appears in both endpoints' lists,
#' so walking straight back along the edge we arrived by must not count. We
#' skip only that EDGE (by its index), not every edge to the parent vertex:
#' two parallel edges u-v are a genuine cycle of length 2, and a self-loop is
#' a cycle. Any other edge to an already visited vertex closes a cycle.
#'
#' O(V + E) time and space. Weights are ignored.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`.
#' @param directed TRUE for one-way edges.
#' @return TRUE or FALSE; `tutorial_error` for an invalid graph.
#' @examples
#' has_cycle(3, list(c(0, 1), c(1, 2), c(2, 0)), directed = TRUE)   # TRUE
#' has_cycle(2, list(c(0, 1)), directed = FALSE)                    # FALSE
#' has_cycle(2, list(c(0, 1), c(0, 1)), directed = FALSE)           # TRUE
has_cycle <- function(n, edges, directed) {
  adj <- graphutil_adjacency(n, edges, directed)
  if (directed) core_has_cycle_directed(adj) else core_has_cycle_undirected(adj, edges)
}

#' Directed cycle check: iterative three-colour DFS (helper of `has_cycle()`).
#'
#' @param adj Result of `graphutil_adjacency(..., directed = TRUE)`.
#' @return TRUE if some edge reaches a GREY (on-path) vertex.
#' @keywords internal
core_has_cycle_directed <- function(adj) {
  white <- 0L; grey <- 1L; black <- 2L
  colour <- rep(white, adj$n)
  # Frames of the simulated recursion: vertex and index of its next neighbour.
  frame_vertex <- integer(adj$n)
  frame_next <- integer(adj$n)
  for (start in seq_len(adj$n) - 1L) {
    if (colour[start + 1L] != white) next
    top <- 1L
    frame_vertex[1L] <- start; frame_next[1L] <- 1L
    colour[start + 1L] <- grey
    while (top > 0L) {
      u <- frame_vertex[top]
      nbrs <- adj$targets[[u + 1L]]
      i <- frame_next[top]
      if (i > length(nbrs)) {      # all neighbours done: u finishes
        colour[u + 1L] <- black
        top <- top - 1L
        next
      }
      frame_next[top] <- i + 1L
      v <- nbrs[i]
      if (colour[v + 1L] == grey) return(TRUE)  # back edge (or self-loop)
      if (colour[v + 1L] == white) {           # tree edge: "call" visit(v)
        colour[v + 1L] <- grey
        top <- top + 1L
        frame_vertex[top] <- v; frame_next[top] <- 1L
      }                                        # black: finished, no cycle through it
    }
  }
  FALSE
}

#' Undirected cycle check: iterative DFS skipping the arrival EDGE (helper of `has_cycle()`).
#'
#' Builds, next to the adjacency lists, the index of the edge behind every
#' adjacency entry (same insertion order: edge k is appended to u's list and
#' then to v's), so the DFS can skip exactly the edge it arrived by.
#'
#' @param adj Result of `graphutil_adjacency(..., directed = FALSE)` (already validated).
#' @param edges The original edge list.
#' @return TRUE if the multigraph has a cycle.
#' @keywords internal
core_has_cycle_undirected <- function(adj, edges) {
  edge_ids <- replicate(adj$n, integer(0), simplify = FALSE)
  for (k in seq_along(edges)) {
    e <- unlist(edges[[k]])
    u <- e[[1]] + 1L; v <- e[[2]] + 1L
    edge_ids[[u]] <- c(edge_ids[[u]], k)
    edge_ids[[v]] <- c(edge_ids[[v]], k)  # a self-loop lands twice in u's list, like in adj
  }
  seen <- logical(adj$n)
  frame_vertex <- integer(adj$n)
  frame_next <- integer(adj$n)
  frame_via <- integer(adj$n)  # index of the edge we arrived by (0 = none)
  for (start in seq_len(adj$n) - 1L) {
    if (seen[start + 1L]) next
    seen[start + 1L] <- TRUE
    top <- 1L
    frame_vertex[1L] <- start; frame_next[1L] <- 1L; frame_via[1L] <- 0L
    while (top > 0L) {
      u <- frame_vertex[top]
      nbrs <- adj$targets[[u + 1L]]
      i <- frame_next[top]
      if (i > length(nbrs)) { top <- top - 1L; next }
      frame_next[top] <- i + 1L
      k <- edge_ids[[u + 1L]][i]
      if (k == frame_via[top]) next  # the edge we came in by: not a cycle
      v <- nbrs[i]
      if (seen[v + 1L]) return(TRUE)  # another way back to a visited vertex
      seen[v + 1L] <- TRUE
      top <- top + 1L
      frame_vertex[top] <- v; frame_next[top] <- 1L; frame_via[top] <- k
    }
  }
  FALSE
}
