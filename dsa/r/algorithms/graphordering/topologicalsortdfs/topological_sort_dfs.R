# algorithms/graphordering/topologicalsortdfs/topological_sort_dfs.R
#
# Topological sort by depth-first search: list the vertices in reverse order
# of the moment their DFS finishes.
#
# Inputs are plain values (n, edges); edges are always directed here. The
# adjacency lists come from algorithms/graphutil/adjacency.R. The DFS is
# iterative (explicit frames, as in ../../graphtraversal/dfs/dfs.R) because R
# allows only a few thousand nested calls.
#
# Author: Animesh Kumar Dubey

#' Topological order as the reverse DFS post-order.
#'
#' Run DFS from vertices 0, 1, ..., n-1 in ascending order (skipping visited
#' ones), neighbours in adjacency order, and append a vertex to `post` when it
#' FINISHES (all its descendants are done). For an edge u -> v in a DAG, v
#' finishes before u, so reversing `post` puts u before v. An edge to a GREY
#' vertex (still on the DFS path) is a back edge, i.e. a cycle (a self-loop
#' too): then no order exists and the result is empty. A plain "visited" flag
#' is not enough to see this; it cannot tell "on the path" from "finished".
#' Deterministic: with no edges and n = 3 the answer is 2 1 0.
#' O(V + E) time, O(V) extra space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of directed edges `c(u, v)` (a third element is ignored).
#' @return Integer vector of all n vertex ids, or `integer(0)` for a cyclic
#'   graph (and for n = 0); `tutorial_error` for an invalid graph.
#' @examples
#' topological_sort_dfs(4, list(c(2, 0), c(0, 1), c(3, 1)))  # 3 2 0 1
topological_sort_dfs <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = TRUE)
  white <- 0L; grey <- 1L; black <- 2L
  colour <- rep(white, adj$n)
  post <- integer(adj$n)
  finished <- 0L
  frame_vertex <- integer(adj$n)  # simulated call stack: vertex ...
  frame_next <- integer(adj$n)    # ... and index of its next neighbour
  for (start in seq_len(adj$n) - 1L) {
    if (colour[start + 1L] != white) next
    top <- 1L
    frame_vertex[1L] <- start; frame_next[1L] <- 1L
    colour[start + 1L] <- grey
    while (top > 0L) {
      u <- frame_vertex[top]
      nbrs <- adj$targets[[u + 1L]]
      i <- frame_next[top]
      if (i > length(nbrs)) {        # u finishes
        colour[u + 1L] <- black
        finished <- finished + 1L
        post[finished] <- u
        top <- top - 1L
        next
      }
      frame_next[top] <- i + 1L
      v <- nbrs[i]
      if (colour[v + 1L] == grey) return(integer(0))  # back edge: cycle
      if (colour[v + 1L] == white) {
        colour[v + 1L] <- grey
        top <- top + 1L
        frame_vertex[top] <- v; frame_next[top] <- 1L
      }
    }
  }
  rev(post)
}
