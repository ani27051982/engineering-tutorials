# datastructures/disjointset/disjoint_set.R
#
# Disjoint-set forest (union-find) over the elements 0..n-1.
#
# Each set is a tree of elements; every element points at its parent and a
# root points at itself. The root is the set's REPRESENTATIVE: two elements
# are in the same set exactly when find() gives the same root.
#
# Two classic tricks keep the trees almost flat:
#   * union by rank: `rank` is an upper bound on a root's tree height; the
#     lower-rank root is hung under the higher-rank one, so heights grow
#     only when two equal ranks meet (and then by one).
#   * path compression: find() re-points every node it passes straight at
#     the root, so the next find on any of them is a single step.
# Together they give O(alpha(n)) amortised per operation, where alpha (the
# inverse Ackermann function) is at most 4 for any n you will ever meet.
#
# The exact union rule matters because callers (and the fixtures) see which
# element is the root:
#   rank[ra] <  rank[rb]  ->  parent[ra] = rb
#   rank[ra] >  rank[rb]  ->  parent[rb] = ra
#   equal                 ->  parent[rb] = ra, rank[ra] += 1   (the FIRST argument's root wins)
# Path compression never changes which node is the root.
#
# Invariants: `parent`, `rank` and `set_size` are integer vectors indexed by
# element + 1; set_size is only meaningful at roots; `sets` counts the roots.
#
# Author: Animesh Kumar Dubey

#' Union-find with union by rank and path compression.
#'
#' Complexity: `find`, `union`, `connected`, `size_of` O(alpha(n)) amortised
#' (effectively constant); `count` O(1); `groups` O(n alpha(n) + n log n).
#'
#' @examples
#' ds <- DisjointSet$new(5)
#' ds$union(0, 1); ds$union(3, 4)
#' ds$connected(1, 0)   # TRUE
#' ds$count()           # 3
#' ds$groups()          # list(c(0, 1), 2, c(3, 4))
DisjointSet <- R6::R6Class("DisjointSet",
  public = list(
    #' @description n singleton sets {0}, {1}, ..., {n-1}. O(n).
    #' @param n Number of elements (non-negative whole number).
    initialize = function(n) {
      n <- as.integer(as_whole_count(n, "n"))
      private$parent <- seq_len(n) - 1L        # every element is its own root
      private$rank <- integer(n)
      private$set_size <- rep(1L, n)
      private$sets <- n
    },

    #' @description Representative (root) of x's set, compressing the path. O(alpha(n)) amortised.
    #' @param x An element in `[0, n - 1]`.
    #' @return The root, an integer; `tutorial_index_error` out of range.
    find = function(x) {
      x <- check_index(x, length(private$parent))
      parent <- private$parent
      private$parent <- NULL                   # detach: the writes below are in place
      root <- x
      while (parent[root + 1L] != root) root <- parent[root + 1L]
      # Second pass: point every node on the path directly at the root.
      while (parent[x + 1L] != root) {
        following <- parent[x + 1L]
        parent[x + 1L] <- root
        x <- following
      }
      private$parent <- parent
      root
    },

    #' @description Merge the sets of a and b (union by rank, ties go to a's root). O(alpha(n)) amortised.
    #' @param a,b Elements in `[0, n - 1]`.
    #' @return TRUE if two sets were merged, FALSE if a and b were already together.
    union = function(a, b) {
      ra <- self$find(a)
      rb <- self$find(b)
      if (ra == rb) return(FALSE)
      rank_a <- private$rank[ra + 1L]
      rank_b <- private$rank[rb + 1L]
      if (rank_a < rank_b) {
        private$link(ra, rb)
      } else if (rank_a > rank_b) {
        private$link(rb, ra)
      } else {
        private$link(rb, ra)
        rank <- private$rank
        private$rank <- NULL
        rank[ra + 1L] <- rank_a + 1L             # only a tie makes the tree taller
        private$rank <- rank
      }
      private$sets <- private$sets - 1L
      TRUE
    },

    #' @description Whether a and b are in the same set. O(alpha(n)) amortised.
    #' @param a,b Elements in `[0, n - 1]`.
    #' @return TRUE or FALSE.
    connected = function(a, b) self$find(a) == self$find(b),

    #' @description Number of disjoint sets. O(1).
    #' @return An integer.
    count = function() private$sets,

    #' @description Number of elements in x's set. O(alpha(n)) amortised.
    #' @param x An element in `[0, n - 1]`.
    #' @return An integer.
    size_of = function(x) private$set_size[self$find(x) + 1L],

    #' @description Every set as an ascending vector; sets ordered by their smallest element. O(n log n).
    #' @return A list of integer vectors.
    groups = function() {
      n <- length(private$parent)
      if (n == 0L) return(list())
      roots <- vapply(seq_len(n) - 1L, self$find, integer(1))
      # Visiting elements in ascending order means each group is filled in
      # ascending order, and groups appear in order of their smallest element.
      groups <- split(seq_len(n) - 1L, factor(roots, levels = unique(roots)))
      unname(groups)
    }
  ),

  private = list(
    parent = NULL,
    rank = NULL,
    set_size = NULL,
    sets = 0L,

    # Hang root `child` under root `new_root`. Each vector is detached
    # before the write so R changes it in place instead of copying it
    # (see the copy-on-modify note in datastructures/array/dynamic_array.R).
    link = function(child, new_root) {
      parent <- private$parent
      private$parent <- NULL
      parent[child + 1L] <- new_root
      private$parent <- parent
      set_size <- private$set_size
      private$set_size <- NULL
      set_size[new_root + 1L] <- set_size[new_root + 1L] + set_size[child + 1L]
      private$set_size <- set_size
    }
  )
)
