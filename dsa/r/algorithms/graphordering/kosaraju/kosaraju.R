# algorithms/graphordering/kosaraju/kosaraju.R
#
# Kosaraju's algorithm: strongly connected components with two depth-first
# passes, one on the graph and one on its transpose.
#
# Inputs are plain values (n, edges); edges are always directed here. The
# adjacency lists come from algorithms/graphutil/adjacency.R. Both DFS passes
# are iterative (explicit frames) because R allows only a few thousand nested
# calls.
#
# Author: Animesh Kumar Dubey

#' Strongly connected components (Kosaraju, two passes).
#'
#' Pass 1: DFS over vertices 0..n-1 on the graph, recording each vertex when
#' it FINISHES. Pass 2: on the TRANSPOSED graph (every edge reversed), start a
#' DFS from each unassigned vertex in DECREASING finish time; each such DFS
#' tree is exactly one SCC. Why: the vertex that finishes last lies in a
#' "source" component of the component graph; reversing the edges turns it
#' into a sink, so the second DFS cannot leak out of that component, and the
#' components already assigned block the way into the others. (Running pass
#' 2 on the original graph instead would merge components.)
#'
#' Output is NORMALISED: each component sorted ascending, components ordered
#' by their smallest vertex, so it matches `tarjan()` exactly. A self-loop
#' does not merge anything. O(V + E) time and space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of directed edges `c(u, v)` (a third element is ignored).
#' @return A list of integer vectors (normalised; `list()` when n = 0);
#'   `tutorial_error` for an invalid graph.
#' @examples
#' kosaraju(4, list(c(0, 1), c(1, 0), c(1, 2), c(2, 3), c(3, 2)))  # list(c(0, 1), c(2, 3))
kosaraju <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = TRUE)
  n <- adj$n
  # Transpose: v -> u for every u -> v, keeping edge order per vertex.
  reverse <- replicate(n, integer(0), simplify = FALSE)
  for (u in seq_len(n)) {
    for (v in adj$targets[[u]]) reverse[[v + 1L]] <- c(reverse[[v + 1L]], u - 1L)
  }

  frame_vertex <- integer(n)
  frame_next <- integer(n)

  # Pass 1: finish order of an iterative DFS over the original graph.
  seen <- logical(n)
  finish <- integer(n)
  finished <- 0L
  for (start in seq_len(n) - 1L) {
    if (seen[start + 1L]) next
    seen[start + 1L] <- TRUE
    top <- 1L; frame_vertex[1L] <- start; frame_next[1L] <- 1L
    while (top > 0L) {
      u <- frame_vertex[top]
      nbrs <- adj$targets[[u + 1L]]
      i <- frame_next[top]
      if (i > length(nbrs)) {
        finished <- finished + 1L
        finish[finished] <- u
        top <- top - 1L
        next
      }
      frame_next[top] <- i + 1L
      v <- nbrs[i]
      if (!seen[v + 1L]) {
        seen[v + 1L] <- TRUE
        top <- top + 1L; frame_vertex[top] <- v; frame_next[top] <- 1L
      }
    }
  }

  # Pass 2: DFS on the transpose in decreasing finish time; each tree is an SCC.
  assigned <- logical(n)
  components <- list()
  for (start in rev(finish)) {
    if (assigned[start + 1L]) next
    members <- start
    assigned[start + 1L] <- TRUE
    top <- 1L; frame_vertex[1L] <- start; frame_next[1L] <- 1L
    while (top > 0L) {
      u <- frame_vertex[top]
      nbrs <- reverse[[u + 1L]]
      i <- frame_next[top]
      if (i > length(nbrs)) { top <- top - 1L; next }
      frame_next[top] <- i + 1L
      v <- nbrs[i]
      if (!assigned[v + 1L]) {
        assigned[v + 1L] <- TRUE
        members <- c(members, v)
        top <- top + 1L; frame_vertex[top] <- v; frame_next[top] <- 1L
      }
    }
    components[[length(components) + 1L]] <- sort(members)
  }
  # Normalise: order the (already sorted) components by their smallest vertex.
  components[order(vapply(components, function(group) group[[1]], integer(1)))]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the SCCs of a directed graph with two DFS passes.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/graphordering/kosaraju/kosaraju.R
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

    cat("== Kosaraju's strongly connected components ==\n")
    edges <- list(c(0, 1), c(1, 2), c(2, 0), c(2, 3), c(3, 4), c(4, 5), c(5, 3), c(6, 5), c(6, 7), c(7, 6))
    show("kosaraju(8, edges)", kosaraju(8, edges))
    show("kosaraju(3, no edges)", kosaraju(3, list()))       # every vertex alone
    show("kosaraju(2, self-loop)", kosaraju(2, list(c(0, 0))))  # edge case: a self-loop merges nothing
    show("kosaraju(2, edge to 5)", kosaraju(2, list(c(0, 5))))  # error path
  })
}
