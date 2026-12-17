# algorithms/shortestpath/bellmanford/bellman_ford.R
#
# Bellman-Ford: single-source shortest path lengths when edge weights may be
# negative, with detection of negative cycles reachable from the source.
#
# Inputs are plain values (n, edges, directed, source); the edge list is
# validated by algorithms/graphutil/adjacency.R.
#
# Author: Animesh Kumar Dubey

#' Shortest path lengths from `source`, negative weights allowed (Bellman-Ford).
#'
#' Turn the edges into arcs u -> v (an undirected edge gives u -> v AND
#' v -> u, so a negative undirected edge is itself a negative cycle u-v-u).
#' A shortest path without cycles has at most n - 1 edges, and after round r
#' of relaxing EVERY arc every distance is at most the best path with r edges,
#' so n - 1 rounds suffice (we stop early when a round changes nothing). Arcs
#' leaving a still-unreachable vertex are skipped: "infinity + negative
#' weight" must not look like an improvement. If one more round can still
#' improve a distance, some negative cycle is reachable from the source and
#' shortest paths are undefined: error. A negative cycle the source cannot
#' reach is ignored (its vertices simply stay unreachable).
#' O(V * E) time, O(V + E) space.
#'
#' Unreachable vertices are `NA`, not -1: with negative weights -1 is a real
#' distance.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`; a missing w means 1.
#' @param directed TRUE for one-way edges.
#' @param source Start vertex.
#' @return Numeric vector of length n (`NA` = unreachable);
#'   `tutorial_value_error` when a negative cycle is reachable,
#'   `tutorial_error` for an invalid graph.
#' @examples
#' bellman_ford(4, list(c(0, 1, 4), c(0, 2, 5), c(1, 2, -3), c(2, 3, 2)), TRUE, 0)  # 0 4 1 3
bellman_ford <- function(n, edges, directed, source) {
  adj <- graphutil_adjacency(n, edges, directed)  # validates n, edges, directed
  source <- graphutil_check_vertex(source, adj$n)
  # Arcs in edge order (both directions for an undirected edge).
  from <- integer(0); to <- integer(0); weight <- numeric(0)
  for (edge in edges) {
    e <- unlist(edge)
    w <- if (length(e) == 3L) e[[3]] else 1
    from <- c(from, e[[1]]); to <- c(to, e[[2]]); weight <- c(weight, w)
    if (!directed) { from <- c(from, e[[2]]); to <- c(to, e[[1]]); weight <- c(weight, w) }
  }
  dist <- rep(NA_real_, adj$n)
  dist[source + 1L] <- 0
  # One round of relaxation; returns TRUE if any distance improved.
  relax_all <- function() {
    changed <- FALSE
    for (k in seq_along(from)) {
      du <- dist[from[k] + 1L]
      if (is.na(du)) next  # never relax out of an unreachable vertex
      candidate <- du + weight[k]
      dv <- dist[to[k] + 1L]
      if (is.na(dv) || candidate < dv) {
        dist[to[k] + 1L] <<- candidate
        changed <- TRUE
      }
    }
    changed
  }
  for (round in seq_len(max(adj$n - 1L, 0L))) {
    if (!relax_all()) break  # nothing changed: distances are final
  }
  if (relax_all()) raise_value_error("bellman_ford: a negative cycle is reachable from the source")
  dist
}

# ---- Demo -------------------------------------------------------------------

#' Demo: shortest paths with negative weights, and negative-cycle detection.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/shortestpath/bellmanford/bellman_ford.R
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

    cat("== Bellman-Ford ==\n")
    edges <- list(c(0, 1, 4), c(0, 2, 5), c(1, 2, -3), c(2, 3, 2))
    show("bellman_ford(4, edges, source 0)", bellman_ford(4, edges, directed = TRUE, source = 0))
    # A negative cycle that the source cannot reach does not matter.
    show("bellman_ford(unreachable cycle)", bellman_ford(3, list(c(1, 2, -2), c(2, 1, 1)), directed = TRUE, source = 0))
    show("bellman_ford(1, list())", bellman_ford(1, list(), directed = TRUE, source = 0))  # edge case
    show("bellman_ford(negative cycle)", bellman_ford(2, list(c(0, 1, 1), c(1, 0, -2)), directed = TRUE, source = 0))  # error path
  })
}
