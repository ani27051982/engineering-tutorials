# algorithms/graphtraversal/dfs/dfs.R
#
# Depth-first search: go as deep as possible along each branch before
# backtracking, outputting vertices in pre-order.
#
# Inputs are plain values (n, edges, directed, source); the adjacency lists
# come from algorithms/graphutil/adjacency.R and keep edge insertion order.
#
# Author: Animesh Kumar Dubey

#' Depth-first pre-order from `source`.
#'
#' Produces exactly the order of the textbook recursive version
#'   visit(u): mark u; output u; for v in adj[u]: if v unseen: visit(v)
#' but keeps the "call stack" in the tutorial `Stack` (datastructures/stack)
#' as frames (vertex, index of the next neighbour to try). Reason: R allows
#' only a few thousand nested calls, so recursion would fail on a long path
#' (see the named regression test on a 10,000-vertex path).
#' O(V + E) time, O(V) extra space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)` (weights are ignored).
#' @param directed TRUE for one-way edges.
#' @param source Start vertex.
#' @return Integer vector of the reachable vertices in visit order.
#' @examples
#' dfs(4, list(c(0, 1), c(0, 2), c(1, 3)), directed = FALSE, source = 0)  # 0 1 3 2
dfs <- function(n, edges, directed, source) {
  adj <- graphutil_adjacency(n, edges, directed)
  source <- graphutil_check_vertex(source, adj$n)
  seen <- logical(adj$n)
  order <- integer(adj$n)
  visited <- 1L
  frames <- Stack$new()
  seen[source + 1L] <- TRUE
  order[visited] <- source
  frames$push(c(vertex = source, next_index = 1L))
  while (!frames$is_empty()) {
    frame <- frames$pop()
    u <- frame[["vertex"]]
    i <- frame[["next_index"]]
    nbrs <- adj$targets[[u + 1L]]
    if (i > length(nbrs)) next  # all neighbours tried: "return" from visit(u)
    # Come back to u later, at the following neighbour.
    frames$push(c(vertex = u, next_index = i + 1L))
    v <- nbrs[i]
    if (!seen[v + 1L]) {
      seen[v + 1L] <- TRUE
      visited <- visited + 1L
      order[visited] <- v
      frames$push(c(vertex = v, next_index = 1L))  # "call" visit(v)
    }
  }
  order[seq_len(visited)]
}
