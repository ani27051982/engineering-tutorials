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

# ---- Demo -------------------------------------------------------------------

#' Demo: repeatedly removing vertices with no incoming edges.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/graphordering/topologicalsortkahn/topological_sort_kahn.R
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

    cat("== Topological sort (Kahn) ==\n")
    show("topological_sort_kahn(4, 2->0, 0->1, 3->1)", topological_sort_kahn(4, list(c(2, 0), c(0, 1), c(3, 1))))
    edges <- list(c(5, 2), c(5, 0), c(4, 0), c(4, 1), c(2, 3), c(3, 1))
    show("topological_sort_kahn(6, edges)", topological_sort_kahn(6, edges))
    show("topological_sort_kahn(2, 0->1->0)", topological_sort_kahn(2, list(c(0, 1), c(1, 0))))  # edge case: a cycle
    show("topological_sort_kahn(2, edge to 7)", topological_sort_kahn(2, list(c(0, 7))))      # error path
  })
}
