# algorithms/graphtraversal/connectedcomponents/connected_components.R
#
# Connected components of an undirected graph: the groups of vertices that
# can reach each other.
#
# Inputs are plain values (n, edges); edges are always treated as undirected.
# The adjacency lists come from algorithms/graphutil/adjacency.R.
#
# Author: Animesh Kumar Dubey

#' Connected components (BFS from every unvisited vertex).
#'
#' Scan the vertices 0..n-1; each vertex not yet seen starts a new component,
#' and a BFS with the tutorial `Queue` collects everything reachable from it
#' (vertices are marked seen when enqueued, as in ../bfs/bfs.R). Isolated
#' vertices are singleton components.
#'
#' The result is NORMALISED so it does not depend on the traversal order:
#' every component sorted ascending, components ordered by their smallest
#' vertex. Because the outer scan is ascending, each component already starts
#' at its smallest vertex, so only the inside of each component needs sorting.
#' O(V + E) time for the traversal (plus O(V log V) for sorting inside the
#' components), O(V) extra space. Weights are ignored.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`.
#' @return A list of integer vectors (normalised; `list()` when n = 0);
#'   `tutorial_error` for an invalid graph.
#' @examples
#' connected_components(5, list(c(0, 1), c(3, 4)))  # list(c(0, 1), 2, c(3, 4))
connected_components <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = FALSE)
  seen <- logical(adj$n)
  components <- list()
  members <- integer(adj$n)  # reused buffer; `c(members, u)` would copy every time
  for (start in seq_len(adj$n) - 1L) {
    if (seen[start + 1L]) next
    count <- 0L
    pending <- Queue$new()
    seen[start + 1L] <- TRUE
    pending$enqueue(start)
    while (!pending$is_empty()) {
      u <- pending$dequeue()
      count <- count + 1L
      members[count] <- u
      for (v in adj$targets[[u + 1L]]) {
        if (!seen[v + 1L]) {
          seen[v + 1L] <- TRUE
          pending$enqueue(v)
        }
      }
    }
    components[[length(components) + 1L]] <- sort(members[seq_len(count)])
  }
  components
}
