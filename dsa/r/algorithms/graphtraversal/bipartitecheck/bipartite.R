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

# ---- Demo -------------------------------------------------------------------

#' Demo: two-colouring a graph by BFS, or finding an odd cycle.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/graphtraversal/bipartitecheck/bipartite.R
#'
#' The block runs only when Rscript executes this file as a script, where
#' `sys.nframe()` is 0. load_all.R, run_tests.R and
#' dsa_r_check_unique_names() source the file from inside a function
#' (`sys.nframe() > 0`), so for them it does nothing; the demo's helpers live
#' inside local() so it adds no top-level names either.
if (sys.nframe() == 0L) {
  # Load every lesson the way the tests do. source() runs at top level so
  # that load_all.R can find its own folder from the path it was given.
  source(local({
    script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)[[1L]]
    dir <- dirname(normalizePath(sub("^--file=", "", script)))
    while (!file.exists(file.path(dir, "load_all.R"))) {
      if (identical(dirname(dir), dir)) stop("cannot find load_all.R above ", script)
      dir <- dirname(dir)
    }
    file.path(dir, "load_all.R")
  }))
  local({
    # fmt(): one value as text; vectors and lists in [..], strings quoted.
    fmt <- function(x) {
      if (is.null(x)) return("NULL")
      if (is.environment(x)) return(paste0("<", class(x)[[1L]], ">"))
      if (is.list(x)) return(paste0("[", paste(vapply(x, fmt, ""), collapse = ", "), "]"))
      text <- if (is.character(x)) sprintf("\"%s\"", x) else
        vapply(x, function(v) format(v, scientific = FALSE, digits = 10), "")
      if (length(x) == 1L) text else paste0("[", paste(text, collapse = ", "), "]")
    }
    # show(): print "label -> value"; a tutorial error is caught and printed,
    # so the demo can show an error path and keep going.
    show <- function(label, expr) {
      value <- tryCatch(fmt(expr), tutorial_error = function(e) paste("error:", conditionMessage(e)))
      cat(label, " -> ", value, "\n", sep = "")
    }
    say <- function(...) cat(sprintf(...), "\n", sep = "")

    cat("== Bipartite check ==\n")
    show("bipartite_coloring(4-cycle)", bipartite_coloring(4, list(c(0, 1), c(1, 2), c(2, 3), c(3, 0))))
    show("is_bipartite(4-cycle)", is_bipartite(4, list(c(0, 1), c(1, 2), c(2, 3), c(3, 0))))
    show("is_bipartite(triangle)", is_bipartite(3, list(c(0, 1), c(1, 2), c(2, 0))))  # odd cycle
    show("bipartite_coloring(triangle)", bipartite_coloring(3, list(c(0, 1), c(1, 2), c(2, 0))))
    show("is_bipartite(0, list())", is_bipartite(0, list()))  # edge case: TRUE, colouring empty
    show("is_bipartite(2, edge to 4)", is_bipartite(2, list(c(0, 4))))  # error path
  })
}
