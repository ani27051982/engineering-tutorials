# algorithms/graphordering/tarjan/tarjan.R
#
# Tarjan's algorithm: strongly connected components with ONE depth-first
# search, using discovery indexes and low-links.
#
# Inputs are plain values (n, edges); edges are always directed here. The
# adjacency lists come from algorithms/graphutil/adjacency.R. The DFS is
# iterative (explicit frames) because R allows only a few thousand nested
# calls.
#
# Author: Animesh Kumar Dubey

#' Strongly connected components (Tarjan, one pass).
#'
#' Each vertex gets `index[u]` (discovery time) and `low[u]`, the smallest
#' index reachable from u's DFS subtree using tree edges plus at most one edge
#' to a vertex STILL ON THE STACK. Visited vertices are pushed on an explicit
#' component stack. For an edge u -> v:
#' * v not visited: visit v; when it returns, `low[u] = min(low[u], low[v])`;
#' * v on the stack: `low[u] = min(low[u], index[v])`;
#' * v visited but no longer on the stack: ignore it. v's SCC is already
#'   complete, and taking its index would wrongly glue u to it.
#' When u finishes with `low[u] == index[u]`, u is the root of an SCC: pop the
#' component stack down to u. In the iterative form, "when v returns" is the
#' moment v's frame is popped; the frame below it is v's DFS parent.
#'
#' Output is NORMALISED like `kosaraju()`: each component sorted ascending,
#' components ordered by their smallest vertex. A self-loop does not merge
#' anything. O(V + E) time, O(V) extra space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of directed edges `c(u, v)` (a third element is ignored).
#' @return A list of integer vectors (normalised; `list()` when n = 0);
#'   `tutorial_error` for an invalid graph.
#' @examples
#' tarjan(4, list(c(0, 1), c(1, 0), c(1, 2), c(2, 3), c(3, 2)))  # list(c(0, 1), c(2, 3))
tarjan <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = TRUE)
  n <- adj$n
  index <- rep(-1L, n)   # -1 = not visited yet
  low <- integer(n)
  on_stack <- logical(n)
  component_stack <- integer(n)
  stack_top <- 0L
  counter <- 0L
  frame_vertex <- integer(n)
  frame_next <- integer(n)
  components <- list()

  for (start in seq_len(n) - 1L) {
    if (index[start + 1L] != -1L) next
    top <- 0L
    # "Call" visit(start); the same steps are repeated for every tree edge below.
    top <- top + 1L; frame_vertex[top] <- start; frame_next[top] <- 1L
    index[start + 1L] <- counter; low[start + 1L] <- counter; counter <- counter + 1L
    stack_top <- stack_top + 1L; component_stack[stack_top] <- start; on_stack[start + 1L] <- TRUE
    while (top > 0L) {
      u <- frame_vertex[top]
      nbrs <- adj$targets[[u + 1L]]
      i <- frame_next[top]
      if (i <= length(nbrs)) {
        frame_next[top] <- i + 1L
        v <- nbrs[i]
        if (index[v + 1L] == -1L) {           # tree edge: visit v
          top <- top + 1L; frame_vertex[top] <- v; frame_next[top] <- 1L
          index[v + 1L] <- counter; low[v + 1L] <- counter; counter <- counter + 1L
          stack_top <- stack_top + 1L; component_stack[stack_top] <- v; on_stack[v + 1L] <- TRUE
        } else if (on_stack[v + 1L]) {        # edge into the current, unfinished SCC
          low[u + 1L] <- min(low[u + 1L], index[v + 1L])
        }
        next
      }
      # u is finished.
      if (low[u + 1L] == index[u + 1L]) {     # u is the root of an SCC
        members <- integer(0)
        repeat {
          x <- component_stack[stack_top]
          stack_top <- stack_top - 1L
          on_stack[x + 1L] <- FALSE
          members <- c(members, x)
          if (x == u) break
        }
        components[[length(components) + 1L]] <- sort(members)
      }
      top <- top - 1L
      if (top > 0L) {                         # back in the parent: pass the low-link up
        parent <- frame_vertex[top]
        low[parent + 1L] <- min(low[parent + 1L], low[u + 1L])
      }
    }
  }
  components[order(vapply(components, function(group) group[[1]], integer(1)))]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the SCCs of a directed graph in one DFS with low-links.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/graphordering/tarjan/tarjan.R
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

    cat("== Tarjan's strongly connected components ==\n")
    edges <- list(c(0, 1), c(1, 0), c(2, 3), c(3, 2), c(2, 0))
    show("tarjan(4, edges)", tarjan(4, edges))
    big <- list(c(0, 1), c(1, 2), c(2, 0), c(2, 3), c(3, 4), c(4, 5), c(5, 3), c(6, 5), c(6, 7), c(7, 6))
    # Same normalised answer as Kosaraju on the same graph.
    say("tarjan == kosaraju on 8 vertices -> %s", identical(tarjan(8, big), kosaraju(8, big)))
    show("tarjan(0, list())", tarjan(0, list()))        # edge case
    show("tarjan(2, edge to -1)", tarjan(2, list(c(0, -1))))  # error path
  })
}
