# algorithms/minimumspanningtree/kruskal/kruskal.R
#
# Kruskal's algorithm: minimum spanning forest by taking edges cheapest first
# and skipping every edge that would close a cycle.
#
# Inputs are plain values (n, edges); edges are undirected and validated by
# algorithms/graphutil/adjacency.R. The union-find it needs lives here
# (`core_union_find()`), so this lesson does not depend on the disjoint-set
# data-structure lesson; see datastructures/disjointset for the full story.
#
# Author: Animesh Kumar Dubey

#' A small union-find (disjoint-set forest) over 0..n-1, as closures.
#'
#' `find(x)` returns the representative of x's set and compresses the path
#' (every vertex visited is re-pointed at the root). `union(a, b)` links the
#' root of the lower rank under the other root and returns TRUE, or returns
#' FALSE when a and b were already in one set. Union by rank keeps trees
#' O(log n) deep; with path compression too, each operation costs amortised
#' O(alpha(n)), effectively constant. The vectors live in the closure's
#' environment and are updated with `<<-`, so updates are in place.
#'
#' @param n Number of elements.
#' @return `list(find = function(x), union = function(a, b))`, 0-based ids.
#' @keywords internal
core_union_find <- function(n) {
  parent <- seq_len(n)  # 1-based internally: parent[i] == i marks a root
  rank <- integer(n)
  find_root <- function(i) {
    root <- i
    while (parent[root] != root) root <- parent[root]
    while (parent[i] != root) {  # path compression, second pass
      up <- parent[i]
      parent[i] <<- root
      i <- up
    }
    root
  }
  list(
    find = function(x) find_root(x + 1L) - 1L,
    union = function(a, b) {
      ra <- find_root(a + 1L)
      rb <- find_root(b + 1L)
      if (ra == rb) return(FALSE)
      if (rank[ra] < rank[rb]) { tmp <- ra; ra <- rb; rb <- tmp }
      parent[rb] <<- ra                      # lower rank goes under higher rank
      if (rank[ra] == rank[rb]) rank[ra] <<- rank[ra] + 1L
      TRUE
    }
  )
}

#' Minimum spanning forest by Kruskal's algorithm.
#'
#' 1. Sort the edges by weight with a STABLE sort, so equal weights keep their
#'    input order (R's `order()` is stable: ties keep their original order).
#' 2. Walk the sorted edges; accept an edge iff its endpoints are in different
#'    union-find sets, then merge the sets. An edge inside one set would close
#'    a cycle; a self-loop is always inside one set, so it is never taken.
#' Why it is optimal (cut property): the cheapest edge crossing any cut
#' between two of the current trees belongs to some minimum spanning forest.
#' A disconnected graph yields a forest of `n - components` edges, not an
#' error. Negative weights and parallel edges are fine.
#' O(E log E) time for the sort, O(V) extra space for the union-find.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of undirected edges `c(u, v)` or `c(u, v, w)`; w defaults to 1.
#' @return A list of the accepted edges `c(u, v, w)` in acceptance order, each
#'   exactly as given (orientation kept, w filled in as 1 if missing);
#'   `tutorial_error` for an invalid graph.
#' @examples
#' kruskal(3, list(c(0, 1, 4), c(1, 2, 1), c(0, 2, 2)))  # list(c(1, 2, 1), c(0, 2, 2))
kruskal <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = FALSE)  # validates n and edges
  weighted <- lapply(edges, function(edge) {
    e <- as.numeric(unlist(edge))
    if (length(e) == 2L) c(e, 1) else e
  })
  weights <- vapply(weighted, function(e) e[[3]], numeric(1))
  sets <- core_union_find(adj$n)
  chosen <- list()
  for (k in order(weights)) {  # stable: equal weights in input order
    e <- weighted[[k]]
    if (sets$union(e[[1]], e[[2]])) chosen[[length(chosen) + 1L]] <- e
  }
  chosen
}
