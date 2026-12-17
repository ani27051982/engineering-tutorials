# algorithms/graphtraversal/bipartitecheck/bipartite.R
#
# Bipartite check: can the vertices be coloured with two colours so that
# every edge joins different colours? Equivalently: no odd cycle.
#
# Inputs are plain values (n, edges); edges are always treated as undirected.
# The adjacency lists come from algorithms/graphutil/adjacency.R.
#
# Author: Animesh Kumar Dubey

#' Canonical 2-colouring of an undirected graph, or `integer(0)` if none exists.
#'
#' For each start vertex 0..n-1 not yet coloured (a new component), give it
#' colour 0 and BFS with the tutorial `Queue`: every uncoloured neighbour gets
#' the opposite colour; a neighbour that already has the SAME colour proves an
#' odd cycle, so the graph is not bipartite. A self-loop joins a vertex to
#' itself and is caught by the same test. A connected bipartite graph has
#' exactly two 2-colourings (swap the colours); giving each component's
#' smallest vertex colour 0 pins one, so the answer does not depend on BFS
#' versus DFS. O(V + E) time, O(V) space. Weights are ignored.
#'
#' Note that n = 0 also gives `integer(0)` although the empty graph IS
#' bipartite; use `is_bipartite()` for the yes/no question.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`.
#' @return Integer vector of 0/1 per vertex, or `integer(0)` when not
#'   bipartite; `tutorial_error` for an invalid graph.
#' @examples
#' bipartite_coloring(4, list(c(0, 1), c(1, 2), c(2, 3), c(3, 0)))  # 0 1 0 1
#' bipartite_coloring(3, list(c(0, 1), c(1, 2), c(2, 0)))            # integer(0)
bipartite_coloring <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = FALSE)
  colour <- rep(-1L, adj$n)  # -1 = not coloured yet
  for (start in seq_len(adj$n) - 1L) {
    if (colour[start + 1L] != -1L) next
    colour[start + 1L] <- 0L
    pending <- Queue$new()
    pending$enqueue(start)
    while (!pending$is_empty()) {
      u <- pending$dequeue()
      for (v in adj$targets[[u + 1L]]) {
        if (colour[v + 1L] == -1L) {
          colour[v + 1L] <- 1L - colour[u + 1L]
          pending$enqueue(v)
        } else if (colour[v + 1L] == colour[u + 1L]) {
          return(integer(0))  # an edge inside one colour class: odd cycle
        }
      }
    }
  }
  colour
}

#' Is the undirected graph bipartite (2-colourable, no odd cycle)?
#'
#' O(V + E). The empty graph (n = 0) is bipartite.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`.
#' @return TRUE or FALSE; `tutorial_error` for an invalid graph.
#' @examples
#' is_bipartite(4, list(c(0, 1), c(1, 2), c(2, 3), c(3, 0)))  # TRUE
is_bipartite <- function(n, edges) {
  colouring <- bipartite_coloring(n, edges)  # validates the graph first
  length(colouring) > 0L || graphutil_check_vertex_count(n) == 0L
}
