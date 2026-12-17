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

# ---- Demo -------------------------------------------------------------------

#' Demo: the visit order of BFS on undirected and directed graphs.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/graphtraversal/bfs/bfs.R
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

    cat("== Breadth-first search ==\n")
    edges <- list(c(0, 1), c(0, 2), c(1, 3), c(1, 4), c(2, 5))
    show("bfs(6, tree, undirected, source 0)", bfs(6, edges, directed = FALSE, source = 0))
    show("bfs(6, tree, undirected, source 3)", bfs(6, edges, directed = FALSE, source = 3))
    show("bfs(6, tree, directed, source 1)", bfs(6, edges, directed = TRUE, source = 1))
    show("bfs(3, no edges, source 2)", bfs(3, list(), directed = FALSE, source = 2))  # edge case
    show("bfs(3, no edges, source 9)", bfs(3, list(), directed = FALSE, source = 9))  # error path
  })
}
