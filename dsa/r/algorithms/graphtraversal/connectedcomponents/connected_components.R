# algorithms/graphtraversal/connectedcomponents/connected_components.R
#
# Connected components of an undirected graph: the groups of vertices that
# can reach each other.
#
# Inputs are plain values (n, edges); edges are always treated as undirected.
# The adjacency lists come from algorithms/graphutil/adjacency.R.
#
# Author: Animesh Kumar Dubey

#' Connected components (BFS from every unvisited vertex).
#'
#' Scan the vertices 0..n-1; each vertex not yet seen starts a new component,
#' and a BFS with the tutorial `Queue` collects everything reachable from it
#' (vertices are marked seen when enqueued, as in ../bfs/bfs.R). Isolated
#' vertices are singleton components.
#'
#' The result is NORMALISED so it does not depend on the traversal order:
#' every component sorted ascending, components ordered by their smallest
#' vertex. Because the outer scan is ascending, each component already starts
#' at its smallest vertex, so only the inside of each component needs sorting.
#' O(V + E) time for the traversal (plus O(V log V) for sorting inside the
#' components), O(V) extra space. Weights are ignored.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)`.
#' @return A list of integer vectors (normalised; `list()` when n = 0);
#'   `tutorial_error` for an invalid graph.
#' @examples
#' connected_components(5, list(c(0, 1), c(3, 4)))  # list(c(0, 1), 2, c(3, 4))
connected_components <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = FALSE)
  seen <- logical(adj$n)
  components <- list()
  members <- integer(adj$n)  # reused buffer; `c(members, u)` would copy every time
  for (start in seq_len(adj$n) - 1L) {
    if (seen[start + 1L]) next
    count <- 0L
    pending <- Queue$new()
    seen[start + 1L] <- TRUE
    pending$enqueue(start)
    while (!pending$is_empty()) {
      u <- pending$dequeue()
      count <- count + 1L
      members[count] <- u
      for (v in adj$targets[[u + 1L]]) {
        if (!seen[v + 1L]) {
          seen[v + 1L] <- TRUE
          pending$enqueue(v)
        }
      }
    }
    components[[length(components) + 1L]] <- sort(members[seq_len(count)])
  }
  components
}

# ---- Demo -------------------------------------------------------------------

#' Demo: grouping the vertices of an undirected graph.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/graphtraversal/connectedcomponents/connected_components.R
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

    cat("== Connected components ==\n")
    show("connected_components(5, 4-3, 1-0)", connected_components(5, list(c(4, 3), c(1, 0))))
    show("connected_components(4, path)", connected_components(4, list(c(0, 1), c(1, 2), c(2, 3))))
    show("connected_components(0, list())", connected_components(0, list()))  # edge case
    show("connected_components(2, edge to 3)", connected_components(2, list(c(0, 3))))  # error path
  })
}
