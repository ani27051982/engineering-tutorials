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

# ---- Demo -------------------------------------------------------------------

#' Demo: union, find, connected, set sizes and groups.
#'
#' Run it from dsa/r (any other working directory works too: load_all.R is
#' found from this file's own path):
#'
#'     Rscript datastructures/disjointset/disjoint_set.R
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

    cat("== Disjoint set (union-find) ==\n")
    ds <- DisjointSet$new(5)
    say("new(5) -> %d sets %s", ds$count(), fmt(ds$groups()))
    show("union(0, 1)", ds$union(0, 1))
    show("union(3, 4)", ds$union(3, 4))
    show("union(1, 0) (already together)", ds$union(1, 0))
    show("connected(1, 0)", ds$connected(1, 0))
    show("connected(1, 3)", ds$connected(1, 3))
    # Union by size breaks a tie in favour of the first argument's root.
    show("find(1)", ds$find(1))
    show("size_of(4)", ds$size_of(4))
    say("count/groups -> %d %s", ds$count(), fmt(ds$groups()))
    show("union(2, 4)", ds$union(2, 4))
    say("count/groups -> %d %s", ds$count(), fmt(ds$groups()))
    show("find(9)", ds$find(9))  # error path
  })
}
