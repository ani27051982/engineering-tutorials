# algorithms/graphtraversal/bfs/bfs.R
#
# Breadth-first search: visit vertices in order of their distance (in edges)
# from the source, nearest first.
#
# Inputs are plain values (n, edges, directed, source); the adjacency lists
# come from algorithms/graphutil/adjacency.R and keep edge insertion order,
# which is what makes the visit order identical in all six languages.
#
# Author: Animesh Kumar Dubey

#' Breadth-first visit order from `source`.
#'
#' Uses the tutorial `Queue` (datastructures/queue) as the FIFO frontier.
#' A vertex is marked seen when it is ENQUEUED, not when it is dequeued:
#' marking late would let the same vertex be queued several times.
#' O(V + E) time, O(V) extra space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)` (weights are ignored).
#' @param directed TRUE for one-way edges.
#' @param source Start vertex.
#' @return Integer vector of the reachable vertices in visit order.
#' @examples
#' bfs(4, list(c(0, 1), c(0, 2), c(1, 3)), directed = FALSE, source = 0)  # 0 1 2 3
bfs <- function(n, edges, directed, source) {
  adj <- graphutil_adjacency(n, edges, directed)
  source <- graphutil_check_vertex(source, adj$n)
  seen <- logical(adj$n)
  order <- integer(adj$n)  # preallocated; `c(order, u)` would copy every time
  visited <- 0L
  pending <- Queue$new()
  seen[source + 1L] <- TRUE
  pending$enqueue(source)
  while (!pending$is_empty()) {
    u <- pending$dequeue()
    visited <- visited + 1L
    order[visited] <- u
    for (v in adj$targets[[u + 1L]]) {
      if (!seen[v + 1L]) {
        seen[v + 1L] <- TRUE
        pending$enqueue(v)
      }
    }
  }
  order[seq_len(visited)]
}
