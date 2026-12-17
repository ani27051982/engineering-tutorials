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

# ---- Demo -------------------------------------------------------------------

#' Demo: reverse post-order of a DFS, and cycle detection.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/graphordering/topologicalsortdfs/topological_sort_dfs.R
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

    cat("== Topological sort (DFS) ==\n")
    edges <- list(c(5, 2), c(5, 0), c(4, 0), c(4, 1), c(2, 3), c(3, 1))
    show("topological_sort_dfs(6, edges)", topological_sort_dfs(6, edges))
    show("topological_sort_dfs(3, no edges)", topological_sort_dfs(3, list()))
    show("topological_sort_dfs(2, 0->1->0)", topological_sort_dfs(2, list(c(0, 1), c(1, 0))))  # edge case: a cycle
    show("topological_sort_dfs(2, edge to 2)", topological_sort_dfs(2, list(c(0, 2))))     # error path
  })
}
