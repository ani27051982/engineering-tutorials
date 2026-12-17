# algorithms/graphordering/topologicalsortkahn/topological_sort_kahn.R
#
# Topological sort by Kahn's algorithm: order the vertices of a directed
# graph so that every edge u -> v has u before v.
#
# Inputs are plain values (n, edges); edges are always directed here. The
# adjacency lists come from algorithms/graphutil/adjacency.R.
#
# Author: Animesh Kumar Dubey

#' Topological order by Kahn's algorithm.
#'
#' Repeatedly output a vertex with in-degree 0 and "remove" its outgoing
#' edges. The FIFO queue (the tutorial `Queue`) is seeded with the zero
#' in-degree vertices in ascending id, which makes the result deterministic
#' and identical in every language. If there is a cycle, its vertices never
#' reach in-degree 0, so fewer than n vertices are output and the result is
#' empty. O(V + E) time, O(V) extra space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of directed edges `c(u, v)` (a third element is ignored).
#' @return Integer vector of all n vertex ids, or `integer(0)` for a cyclic graph.
#' @examples
#' topological_sort_kahn(4, list(c(2, 0), c(0, 1), c(3, 1)))  # 2 3 0 1
topological_sort_kahn <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = TRUE)
  indegree <- integer(adj$n)
  for (u in seq_len(adj$n)) {
    for (v in adj$targets[[u]]) indegree[v + 1L] <- indegree[v + 1L] + 1L
  }
  ready <- Queue$new()
  for (u in seq_len(adj$n)) if (indegree[u] == 0L) ready$enqueue(u - 1L)
  order <- integer(adj$n)
  emitted <- 0L
  while (!ready$is_empty()) {
    u <- ready$dequeue()
    emitted <- emitted + 1L
    order[emitted] <- u
    for (v in adj$targets[[u + 1L]]) {
      indegree[v + 1L] <- indegree[v + 1L] - 1L
      if (indegree[v + 1L] == 0L) ready$enqueue(v)
    }
  }
  if (emitted == adj$n) order else integer(0)
}
