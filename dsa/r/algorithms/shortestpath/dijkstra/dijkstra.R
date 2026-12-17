# algorithms/shortestpath/dijkstra/dijkstra.R
#
# Dijkstra's algorithm: single-source shortest path lengths on a graph with
# non-negative edge weights.
#
# Inputs are plain values (n, edges, directed, source); the adjacency lists
# come from algorithms/graphutil/adjacency.R and the priority queue is
# GraphMinHeap from algorithms/graphutil/graph_min_heap.R.
#
# Author: Animesh Kumar Dubey

#' Shortest path lengths from `source` (Dijkstra, binary heap).
#'
#' Repeatedly finalise the closest unfinished vertex and relax its edges.
#' The heap uses LAZY DELETION: instead of decreasing a key, push a new
#' entry and skip stale ones when they come out. Weights must be
#' non-negative; a negative edge would break the "popped = final" rule.
#' O((V + E) log V) time, O(V + E) space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`; a missing w means 1.
#' @param directed TRUE for one-way edges.
#' @param source Start vertex.
#' @return Numeric vector of length n: distance to each vertex, -1 for an
#'   unreachable vertex; `tutorial_value_error` on a negative weight.
#' @examples
#' dijkstra(4, list(c(0, 1, 4), c(0, 2, 1), c(2, 1, 2)), directed = TRUE, source = 0)  # 0 3 1 -1
dijkstra <- function(n, edges, directed, source) {
  adj <- graphutil_adjacency(n, edges, directed)
  source <- graphutil_check_vertex(source, adj$n)
  if (any(unlist(adj$weights) < 0)) raise_value_error("dijkstra needs non-negative weights")
  dist <- rep(Inf, adj$n)
  done <- logical(adj$n)
  dist[source + 1L] <- 0
  heap <- GraphMinHeap$new()
  heap$push(0, source)
  while (!heap$is_empty()) {
    entry <- heap$pop()
    u <- entry$value
    if (done[u + 1L]) next  # stale entry: u was already finalised with a smaller distance
    done[u + 1L] <- TRUE
    nbrs <- adj$targets[[u + 1L]]
    ws <- adj$weights[[u + 1L]]
    for (k in seq_along(nbrs)) {
      v <- nbrs[k]
      candidate <- dist[u + 1L] + ws[k]
      if (candidate < dist[v + 1L]) {
        dist[v + 1L] <- candidate
        heap$push(candidate, v)
      }
    }
  }
  dist[is.infinite(dist)] <- -1
  dist
}

# ---- Demo -------------------------------------------------------------------

#' Demo: shortest distances from one source with non-negative weights.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/shortestpath/dijkstra/dijkstra.R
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

    cat("== Dijkstra ==\n")
    edges <- list(c(0, 1, 4), c(0, 2, 1), c(2, 1, 2), c(1, 3, 1))
    # 0 -> 2 -> 1 (cost 3) beats the direct edge 0 -> 1 (cost 4); vertex 4 is unreachable.
    show("dijkstra(5, edges, directed, source 0)", dijkstra(5, edges, directed = TRUE, source = 0))
    show("dijkstra(5, edges, undirected, source 3)", dijkstra(5, edges, directed = FALSE, source = 3))
    show("dijkstra(1, list())", dijkstra(1, list(), directed = TRUE, source = 0))  # edge case
    show("dijkstra(negative weight)", dijkstra(2, list(c(0, 1, -1)), directed = TRUE, source = 0))  # error path
  })
}
