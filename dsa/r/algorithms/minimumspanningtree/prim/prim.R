# algorithms/minimumspanningtree/prim/prim.R
#
# Prim's algorithm: minimum spanning forest by growing one tree at a time,
# always adding the cheapest edge that leaves it.
#
# Inputs are plain values (n, edges); edges are undirected. The adjacency
# lists come from algorithms/graphutil/adjacency.R and the priority queue is
# GraphMinHeap from algorithms/graphutil/graph_min_heap.R.
#
# Author: Animesh Kumar Dubey

#' Minimum spanning forest by Prim's algorithm (lazy version, binary heap).
#'
#' Start a tree at the smallest vertex not yet in the forest (vertex 0
#' first): mark it, push all its edges `(w, u, v)` on a min-heap. Then
#' repeatedly pop the cheapest edge; if its far end v is already in the tree
#' the entry is STALE (v joined through a cheaper edge since it was pushed)
#' and is skipped. Otherwise add v and the edge, and push v's edges to
#' vertices outside the tree. When the heap runs dry the tree is a whole
#' component: restart from the next smallest vertex outside the forest, so a
#' disconnected graph gives a forest, like Kruskal. Self-loops are never
#' taken (their far end is already in the tree).
#' Why it is optimal (cut property): the cheapest edge leaving the tree
#' crosses the cut (tree, rest) and belongs to some minimum spanning tree.
#' "Lazy" means we never decrease a key; we push duplicates and skip stale
#' ones, so the heap holds up to E entries: O(E log E) time, O(V + E) space.
#'
#' When several edges tie, which one the heap returns first is not specified,
#' so for a graph with more than one minimum spanning forest Prim may pick a
#' different (equally light) edge set than Kruskal; the total weight and the
#' edge count always agree.
#'
#' @param n Number of vertices (0..n-1).
#' @param edges List of undirected edges `c(u, v)` or `c(u, v, w)`; w defaults to 1.
#' @return A list of chosen edges `c(u, v, w)`, u being the endpoint already
#'   in the tree; `tutorial_error` for an invalid graph.
#' @examples
#' prim(3, list(c(0, 1, 4), c(1, 2, 1), c(0, 2, 2)))  # list(c(0, 2, 2), c(2, 1, 1))
prim <- function(n, edges) {
  adj <- graphutil_adjacency(n, edges, directed = FALSE)
  in_tree <- logical(adj$n)
  chosen <- list()
  heap <- GraphMinHeap$new()
  # Push u's edges to vertices outside the tree.
  push_edges_of <- function(u) {
    nbrs <- adj$targets[[u + 1L]]
    ws <- adj$weights[[u + 1L]]
    for (k in seq_along(nbrs)) {
      if (!in_tree[nbrs[k] + 1L]) heap$push(ws[k], c(u, nbrs[k], ws[k]))
    }
  }
  for (root in seq_len(adj$n) - 1L) {
    if (in_tree[root + 1L]) next
    in_tree[root + 1L] <- TRUE  # start a new tree of the forest
    push_edges_of(root)
    while (!heap$is_empty()) {
      e <- heap$pop()$value
      v <- e[[2]]
      if (in_tree[v + 1L]) next  # stale entry
      in_tree[v + 1L] <- TRUE
      chosen[[length(chosen) + 1L]] <- e
      push_edges_of(v)
    }
  }
  chosen
}

# ---- Demo -------------------------------------------------------------------

#' Demo: growing one tree from vertex 0 with a min-heap of crossing edges.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript algorithms/minimumspanningtree/prim/prim.R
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

    cat("== Prim's minimum spanning tree ==\n")
    edges <- list(c(0, 1, 2), c(0, 3, 6), c(1, 2, 3), c(1, 3, 8), c(1, 4, 5), c(2, 4, 7), c(3, 4, 9))
    chosen <- prim(5, edges)
    total <- function(es) sum(vapply(es, `[`, numeric(1), 3))
    say("prim(5, 7 edges) -> %s, total %s", fmt(chosen), fmt(total(chosen)))
    say("same total as kruskal -> %s", total(chosen) == total(kruskal(5, edges)))
    show("prim(1, list())", prim(1, list()))            # edge case
    show("prim(2, edge to 3)", prim(2, list(c(0, 3, 1))))  # error path
  })
}
