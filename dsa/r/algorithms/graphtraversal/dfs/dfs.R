# algorithms/graphtraversal/dfs/dfs.R
#
# Depth-first search: go as deep as possible along each branch before
# backtracking, outputting vertices in pre-order.
#
# Inputs are plain values (n, edges, directed, source); the adjacency lists
# come from algorithms/graphutil/adjacency.R and keep edge insertion order.
#
# Author: Animesh Kumar Dubey

#' Depth-first pre-order from `source`.
#'
#' Produces exactly the order of the textbook recursive version
#'   visit(u): mark u; output u; for v in adj[u]: if v unseen: visit(v)
#' but keeps the "call stack" in the tutorial `Stack` (datastructures/stack)
#' as frames (vertex, index of the next neighbour to try). Reason: R allows
#' only a few thousand nested calls, so recursion would fail on a long path
#' (see the named regression test on a 10,000-vertex path).
#' O(V + E) time, O(V) extra space.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of `c(u, v)` or `c(u, v, w)` (weights are ignored).
#' @param directed TRUE for one-way edges.
#' @param source Start vertex.
#' @return Integer vector of the reachable vertices in visit order.
#' @examples
#' dfs(4, list(c(0, 1), c(0, 2), c(1, 3)), directed = FALSE, source = 0)  # 0 1 3 2
dfs <- function(n, edges, directed, source) {
  adj <- graphutil_adjacency(n, edges, directed)
  source <- graphutil_check_vertex(source, adj$n)
  seen <- logical(adj$n)
  order <- integer(adj$n)
  visited <- 1L
  frames <- Stack$new()
  seen[source + 1L] <- TRUE
  order[visited] <- source
  frames$push(c(vertex = source, next_index = 1L))
  while (!frames$is_empty()) {
    frame <- frames$pop()
    u <- frame[["vertex"]]
    i <- frame[["next_index"]]
    nbrs <- adj$targets[[u + 1L]]
    if (i > length(nbrs)) next  # all neighbours tried: "return" from visit(u)
    # Come back to u later, at the following neighbour.
    frames$push(c(vertex = u, next_index = i + 1L))
    v <- nbrs[i]
    if (!seen[v + 1L]) {
      seen[v + 1L] <- TRUE
      visited <- visited + 1L
      order[visited] <- v
      frames$push(c(vertex = v, next_index = 1L))  # "call" visit(v)
    }
  }
  order[seq_len(visited)]
}

# ---- Demo -------------------------------------------------------------------

#' Demo: the pre-order visit order of DFS.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/graphtraversal/dfs/dfs.R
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

    cat("== Depth-first search ==\n")
    edges <- list(c(0, 1), c(0, 2), c(1, 3), c(1, 4), c(2, 5))
    show("dfs(6, tree, undirected, source 0)", dfs(6, edges, directed = FALSE, source = 0))
    show("dfs(6, tree, undirected, source 5)", dfs(6, edges, directed = FALSE, source = 5))
    show("dfs(6, tree, directed, source 2)", dfs(6, edges, directed = TRUE, source = 2))
    show("dfs(1, no edges, source 0)", dfs(1, list(), directed = FALSE, source = 0))  # edge case
    show("dfs(3, no edges, source -1)", dfs(3, list(), directed = FALSE, source = -1))  # error path
  })
}
