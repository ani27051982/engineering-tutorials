# algorithms/graph/graph.R
#
# Graph stored as adjacency lists, with BFS, DFS, Dijkstra and topological
# sort (Kahn's algorithm).
#
# Vertices are the whole numbers 0..n-1 (0-based, like the shared fixtures
# and the other languages). Internally vertex v lives at list position v + 1.
#
# Invariants:
#   * targets[[u + 1]] and weights[[u + 1]] have the same length and list
#     u's outgoing edges in insertion order (this order decides BFS/DFS order)
#   * an undirected edge {u, v} is appended to u's list AND to v's list at the
#     moment it is added

#' Directed or undirected weighted graph on vertices 0..n-1.
#'
#' Complexity with V vertices and E edges: `add_edge` O(deg) (R vectors
#' are copied when appended, still cheap for teaching-size graphs), `bfs`,
#' `dfs`, `topological_sort` O(V + E), `dijkstra` O((V + E) log V).
#'
#' @examples
#' g <- Graph$new(4, directed = FALSE)
#' g$add_edge(0, 1); g$add_edge(0, 2); g$add_edge(1, 3)
#' g$bfs(0)       # 0 1 2 3
#' g$dfs(0)       # 0 1 3 2
#' g$dijkstra(0)  # 0 1 1 2
Graph <- R6::R6Class("Graph",
  public = list(
    #' @description Create a graph with `n` vertices and no edges.
    #' @param n Number of vertices (a non-negative whole number).
    #' @param directed TRUE for a directed graph.
    initialize = function(n, directed = FALSE) {
      if (!is.numeric(n) || length(n) != 1L || is.na(n) || n < 0 || n != floor(n)) {
        raise_value_error("n must be a non-negative whole number")
      }
      private$n <- as.integer(n)
      private$directed <- isTRUE(directed)
      private$targets <- replicate(private$n, integer(0), simplify = FALSE)
      private$weights <- replicate(private$n, numeric(0), simplify = FALSE)
    },

    #' @description Add an edge u -> v (and v -> u when undirected).
    #' @param u,v Vertex ids in `[0, n - 1]`.
    #' @param w Edge weight (default 1).
    #' @return NULL, invisibly.
    add_edge = function(u, v, w = 1) {
      u <- private$check_vertex(u)
      v <- private$check_vertex(v)
      if (!is.numeric(w) || length(w) != 1L || is.na(w)) raise_value_error("weight must be a single number")
      private$append(u, v, w)
      if (!private$directed) private$append(v, u, w)
      invisible(NULL)
    },

    #' @description Out-neighbours of `u` in insertion order.
    #' @param u Vertex id.
    #' @return Integer vector of 0-based vertex ids.
    neighbors = function(u) {
      u <- private$check_vertex(u)
      private$targets[[u + 1L]]
    },

    #' @description Number of vertices.
    #' @return An integer.
    vertex_count = function() private$n,

    #' @description Whether edges are one-way.
    #' @return TRUE or FALSE.
    is_directed = function() private$directed,

    #' @description Breadth-first order from `source`. O(V + E).
    #'
    #' Uses the tutorial `Queue` (datastructures/queue). A vertex is marked
    #' seen when it is *enqueued*, not when it is dequeued; marking late
    #' would let the same vertex be queued several times.
    #' @param source Start vertex.
    #' @return Integer vector of visited vertices in visit order.
    bfs = function(source) {
      source <- private$check_vertex(source)
      seen <- logical(private$n)
      order <- integer(private$n)  # preallocated; `c(order, u)` would copy every time
      visited <- 0L
      pending <- Queue$new()
      seen[source + 1L] <- TRUE
      pending$enqueue(source)
      while (!pending$is_empty()) {
        u <- pending$dequeue()
        visited <- visited + 1L
        order[visited] <- u
        for (v in private$targets[[u + 1L]]) {
          if (!seen[v + 1L]) {
            seen[v + 1L] <- TRUE
            pending$enqueue(v)
          }
        }
      }
      order[seq_len(visited)]
    },

    #' @description Depth-first pre-order from `source`. O(V + E).
    #'
    #' Produces exactly the order of the textbook recursive version
    #'   visit(u): mark u; output u; for v in adj[u]: if v unseen: visit(v)
    #' but keeps the "call stack" in the tutorial `Stack` as frames
    #' (vertex, index of the next neighbour to try). Reason: R allows only
    #' about 5,000 nested calls, so recursion would fail on a long path.
    #' @param source Start vertex.
    #' @return Integer vector of visited vertices in visit order.
    dfs = function(source) {
      source <- private$check_vertex(source)
      seen <- logical(private$n)
      order <- integer(private$n)
      visited <- 1L
      frames <- Stack$new()
      seen[source + 1L] <- TRUE
      order[visited] <- source
      frames$push(c(vertex = source, next_index = 1L))
      while (!frames$is_empty()) {
        frame <- frames$pop()
        u <- frame[["vertex"]]
        i <- frame[["next_index"]]
        nbrs <- private$targets[[u + 1L]]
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
    },

    #' @description Single-source shortest path lengths (Dijkstra). O((V + E) log V).
    #'
    #' Uses `MinHeap` with lazy deletion: instead of decreasing a key, we push
    #' a new entry and skip stale ones when they come out. Weights must be
    #' non-negative; a negative edge would break the "popped = final" rule.
    #' @param source Start vertex.
    #' @return Numeric vector of distances, -1 for unreachable vertices.
    dijkstra = function(source) {
      source <- private$check_vertex(source)
      if (any(unlist(private$weights) < 0)) raise_value_error("dijkstra needs non-negative weights")
      dist <- rep(Inf, private$n)
      done <- logical(private$n)
      dist[source + 1L] <- 0
      heap <- MinHeap$new()
      heap$push(0, source)
      while (!heap$is_empty()) {
        entry <- heap$pop()
        u <- entry$value
        if (done[u + 1L]) next  # stale entry: u was already finalised with a smaller distance
        done[u + 1L] <- TRUE
        nbrs <- private$targets[[u + 1L]]
        ws <- private$weights[[u + 1L]]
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
    },

    #' @description Topological order by Kahn's algorithm. O(V + E).
    #'
    #' Repeatedly output a vertex with in-degree 0 and "remove" its edges.
    #' The FIFO queue (the tutorial `Queue`) is seeded with the zero
    #' in-degree vertices in ascending id, which makes the result
    #' deterministic. If a cycle exists, its vertices never reach in-degree 0,
    #' so fewer than n vertices are output and we return an empty vector.
    #' @return Integer vector of vertex ids, or `integer(0)` for a cyclic graph.
    topological_sort = function() {
      if (!private$directed) raise_value_error("topological_sort needs a directed graph")
      indegree <- integer(private$n)
      for (u in seq_len(private$n)) {
        for (v in private$targets[[u]]) indegree[v + 1L] <- indegree[v + 1L] + 1L
      }
      ready <- Queue$new()
      for (u in seq_len(private$n)) if (indegree[u] == 0L) ready$enqueue(u - 1L)
      order <- integer(private$n)
      emitted <- 0L
      while (!ready$is_empty()) {
        u <- ready$dequeue()
        emitted <- emitted + 1L
        order[emitted] <- u
        for (v in private$targets[[u + 1L]]) {
          indegree[v + 1L] <- indegree[v + 1L] - 1L
          if (indegree[v + 1L] == 0L) ready$enqueue(v)
        }
      }
      if (emitted == private$n) order else integer(0)
    }
  ),

  private = list(
    n = 0L,
    directed = FALSE,
    targets = NULL,
    weights = NULL,

    check_vertex = function(u) {
      if (!is.numeric(u) || length(u) != 1L || is.na(u) || u != floor(u) || u < 0 || u >= private$n) {
        raise_index_error(u, private$n)
      }
      as.integer(u)
    },

    # Append one edge to u's lists. Detach/re-attach so R does not copy the
    # outer list of all n adjacency vectors on every edge (see the
    # performance note in datastructures/array/dynamic_array.R).
    append = function(u, v, w) {
      targets <- private$targets; weights <- private$weights
      private$targets <- NULL; private$weights <- NULL
      targets[[u + 1L]] <- c(targets[[u + 1L]], v)
      weights[[u + 1L]] <- c(weights[[u + 1L]], w)
      private$targets <- targets; private$weights <- weights
    }
  )
)
