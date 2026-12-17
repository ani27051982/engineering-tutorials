# algorithms/minimumspanningtree/prim/prim.R
#
# Prim's algorithm: minimum spanning forest by growing one tree at a time,
# always adding the cheapest edge that leaves it.
#
# Inputs are plain values (n, edges); edges are undirected. The adjacency
# lists come from algorithms/graphutil/adjacency.R and the priority queue is
# GraphMinHeap from algorithms/graphutil/graph_min_heap.R.
#
# Author: Animesh Kumar Dubey

#' Minimum spanning forest by Prim's algorithm (lazy version, binary heap).
#'
#' Start a tree at the smallest vertex not yet in the forest (vertex 0
#' first): mark it, push all its edges `(w, u, v)` on a min-heap. Then
#' repeatedly pop the cheapest edge; if its far end v is already in the tree
#' the entry is STALE (v joined through a cheaper edge since it was pushed)
#' and is skipped. Otherwise add v and the edge, and push v's edges to
#' vertices outside the tree. When the heap runs dry the tree is a whole
#' component: restart from the next smallest vertex outside the forest, so a
#' disconnected graph gives a forest, like Kruskal. Self-loops are never
#' taken (their far end is already in the tree).
#' Why it is optimal (cut property): the cheapest edge leaving the tree
#' crosses the cut (tree, rest) and belongs to some minimum spanning tree.
#' "Lazy" means we never decrease a key; we push duplicates and skip stale
#' ones, so the heap holds up to E entries: O(E log E) time, O(V + E) space.
#'
#' When several edges tie, which one the heap returns first is not specified,
#' so for a graph with more than one minimum spanning forest Prim may pick a
#' different (equally light) edge set than Kruskal; the total weight and the
#' edge count always agree.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of undirected edges `c(u, v)` or `c(u, v, w)`; w defaults to 1.
#' @return A list of chosen edges `c(u, v, w)`, u being the endpoint already
#'   in the tree; `tutorial_error` for an invalid graph.
#' @examples
#' prim(3, list(c(0, 1, 4), c(1, 2, 1), c(0, 2, 2)))  # list(c(0, 2, 2), c(2, 1, 1))
prim <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = FALSE)
  in_tree <- logical(adj$n)
  chosen <- list()
  heap <- GraphMinHeap$new()
  # Push u's edges to vertices outside the tree.
  push_edges_of <- function(u) {
    nbrs <- adj$targets[[u + 1L]]
    ws <- adj$weights[[u + 1L]]
    for (k in seq_along(nbrs)) {
      if (!in_tree[nbrs[k] + 1L]) heap$push(ws[k], c(u, nbrs[k], ws[k]))
    }
  }
  for (root in seq_len(adj$n) - 1L) {
    if (in_tree[root + 1L]) next
    in_tree[root + 1L] <- TRUE  # start a new tree of the forest
    push_edges_of(root)
    while (!heap$is_empty()) {
      e <- heap$pop()$value
      v <- e[[2]]
      if (in_tree[v + 1L]) next  # stale entry
      in_tree[v + 1L] <- TRUE
      chosen[[length(chosen) + 1L]] <- e
      push_edges_of(v)
    }
  }
  chosen
}
