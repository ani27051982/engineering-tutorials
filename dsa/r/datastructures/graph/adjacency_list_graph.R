# datastructures/graph/adjacency_list_graph.R
#
# Simple unweighted graph stored as ADJACENCY LISTS: for each vertex, the
# vector of its (out-)neighbours. Space O(V + E): the right choice for the
# sparse graphs met in practice (road maps, social networks, dependencies).
#
# Representation: `adj` is an R list of n integer vectors; adj[[u + 1]] holds
# the 0-based neighbours of vertex u in insertion order. For an UNDIRECTED
# graph every edge {u, v} is stored twice (v in u's list and u in v's list)
# but counted once.
#
# Invariants: no self-loops, no vertex twice in one list, edge_count equals
# the number of stored entries (directed) or half of it (undirected).
#
# Note: neighbors() returns the list SORTED, as the contract asks. The graph
# ALGORITHM lessons (algorithms/graphutil) keep insertion order instead;
# don't mix the two up.
#
# Author: Animesh Kumar Dubey

#' Graph on vertices 0..n-1 stored as adjacency lists.
#'
#' Complexity (V vertices, E edges, deg = degree of u): `add_edge`,
#' `remove_edge`, `has_edge` O(deg); `neighbors` O(deg log deg);
#' `degree` O(1); `in_degree` O(V + E) for a directed graph; `edges`
#' O(V + E + E log E); `vertex_count`, `edge_count` O(1); space O(V + E).
#'
#' @examples
#' g <- AdjacencyListGraph$new(4, directed = FALSE)
#' g$add_edge(0, 2); g$add_edge(0, 1)
#' g$neighbors(0)     # 1 2
#' g$add_edge(2, 0)   # FALSE: the undirected edge {0, 2} already exists
#' g$edges()          # list(c(0, 1), c(0, 2))
AdjacencyListGraph <- R6::R6Class("AdjacencyListGraph",
  public = list(
    #' @description Create a graph with vertices 0..n-1 and no edges.
    #' @param n Number of vertices (non-negative whole number).
    #' @param directed TRUE for a directed graph.
    initialize = function(n, directed) {
      private$n <- ds_graph_check_args(n, directed)
      private$directed <- directed
      private$adj <- rep(list(integer(0)), private$n)
      private$m <- 0L
    },

    #' @description Add the edge u -> v (and v -> u when undirected). O(deg).
    #' @param u,v Vertices in `[0, n - 1]`, different from each other.
    #' @return TRUE if added, FALSE if it already existed;
    #'   `tutorial_index_error` out of range, `tutorial_value_error` for a self-loop.
    add_edge = function(u, v) {
      uv <- ds_graph_check_new_edge(u, v, private$n)
      if (uv[2] %in% private$adj[[uv[1] + 1L]]) return(FALSE)
      private$append(uv[1], uv[2])
      if (!private$directed) private$append(uv[2], uv[1])
      private$m <- private$m + 1L
      TRUE
    },

    #' @description Remove the edge u -> v (both directions when undirected). O(deg).
    #' @param u,v Vertices in `[0, n - 1]`.
    #' @return TRUE if removed, FALSE if absent; `tutorial_index_error` out of range.
    remove_edge = function(u, v) {
      u <- ds_graph_check_vertex(u, private$n)
      v <- ds_graph_check_vertex(v, private$n)
      if (!(v %in% private$adj[[u + 1L]])) return(FALSE)
      private$drop(u, v)
      if (!private$directed) private$drop(v, u)   # forgetting this leaves half an edge
      private$m <- private$m - 1L
      TRUE
    },

    #' @description Whether the edge u -> v exists. O(deg).
    #' @param u,v Vertices in `[0, n - 1]`.
    #' @return TRUE or FALSE; `tutorial_index_error` out of range.
    has_edge = function(u, v) {
      u <- ds_graph_check_vertex(u, private$n)
      v <- ds_graph_check_vertex(v, private$n)
      v %in% private$adj[[u + 1L]]
    },

    #' @description Neighbours of u (out-neighbours when directed), ascending. O(deg log deg).
    #' @param u A vertex in `[0, n - 1]`.
    #' @return An integer vector; `tutorial_index_error` out of range.
    neighbors = function(u) {
      u <- ds_graph_check_vertex(u, private$n)
      sort(private$adj[[u + 1L]], method = "radix")
    },

    #' @description Number of neighbours (out-degree when directed). O(1).
    #' @param u A vertex in `[0, n - 1]`.
    #' @return An integer; `tutorial_index_error` out of range.
    degree = function(u) {
      u <- ds_graph_check_vertex(u, private$n)
      length(private$adj[[u + 1L]])
    },

    #' @description Number of edges INTO u (same as `degree` when undirected).
    #'   A list only knows outgoing edges, so a directed graph scans every list: O(V + E).
    #' @param u A vertex in `[0, n - 1]`.
    #' @return An integer; `tutorial_index_error` out of range.
    in_degree = function(u) {
      u <- ds_graph_check_vertex(u, private$n)
      if (!private$directed) return(length(private$adj[[u + 1L]]))
      sum(vapply(private$adj, function(targets) u %in% targets, logical(1)))
    },

    #' @description Every edge as `c(u, v)`, sorted lexicographically; an
    #'   undirected edge is listed once, with u < v. O(V + E log E).
    #' @return A list of integer pairs.
    edges = function() {
      from <- rep(seq_len(private$n) - 1L, lengths(private$adj))
      to <- unlist(private$adj, use.names = FALSE)
      if (is.null(to)) return(list())
      if (!private$directed) {
        keep <- from < to
        from <- from[keep]
        to <- to[keep]
      }
      ds_graph_sorted_edges(from, to)
    },

    #' @description Number of vertices. O(1).
    #' @return An integer.
    vertex_count = function() private$n,

    #' @description Number of edges (an undirected edge counts once). O(1).
    #' @return An integer.
    edge_count = function() private$m
  ),

  private = list(
    n = 0L,
    directed = FALSE,
    adj = NULL,
    m = 0L,

    # Append v to u's list (detach, modify, re-attach: O(deg), not O(V)).
    append = function(u, v) {
      adj <- private$adj
      private$adj <- NULL
      adj[[u + 1L]] <- c(adj[[u + 1L]], v)
      private$adj <- adj
    },

    # Remove v from u's list.
    drop = function(u, v) {
      adj <- private$adj
      private$adj <- NULL
      adj[[u + 1L]] <- adj[[u + 1L]][adj[[u + 1L]] != v]
      private$adj <- adj
    }
  )
)

# ---- Demo -------------------------------------------------------------------

#' Demo: adding and removing edges, neighbours and degrees in both representations.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/graph/adjacency_list_graph.R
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

    cat("== Graph (adjacency list and adjacency matrix) ==\n")
    g <- AdjacencyListGraph$new(4, directed = FALSE)
    show("list: add_edge(0, 2)", g$add_edge(0, 2))
    g$add_edge(0, 1); g$add_edge(2, 3)
    show("list: add_edge(2, 0) (same undirected edge)", g$add_edge(2, 0))
    show("list: neighbors(0)", g$neighbors(0))
    say("list: degree(0) %d, edges %s, %d vertices, %d edges",
        g$degree(0), fmt(g$edges()), g$vertex_count(), g$edge_count())
    show("list: remove_edge(0, 1)", g$remove_edge(0, 1))
    show("list: has_edge(1, 0)", g$has_edge(1, 0))

    m <- AdjacencyMatrixGraph$new(3, directed = TRUE)
    m$add_edge(0, 1); m$add_edge(2, 1)
    # Directed: 0 -> 1 does not imply 1 -> 0.
    say("matrix: add 0->1, 2->1 -> has_edge(1, 0) %s, in_degree(1) %d, degree(1) %d",
        m$has_edge(1, 0), m$in_degree(1), m$degree(1))
    show("matrix: edges", m$edges())
    show("isolated vertex neighbors(0) on a new list graph", AdjacencyListGraph$new(2, directed = FALSE)$neighbors(0))
    show("list: add_edge(1, 1)", g$add_edge(1, 1))  # error path: no self-loops
    show("list: add_edge(0, 9)", g$add_edge(0, 9))  # error path: no such vertex
  })
}
