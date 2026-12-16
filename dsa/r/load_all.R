# load_all.R
#
# Sources every file of the R DSA tutorial into the global environment, in a
# fixed order: shared helpers first, then data structures, then algorithms.
# The order matters because later topics build on earlier ones
# (BinarySearchTree uses Stack and Queue; Graph uses Queue, Stack, MinHeap).
#
# Usage, from any working directory:
#   source("path/to/dsa/r/load_all.R")
#   arr <- DynamicArray$new()
#
# Requires the R6 package (install.packages("R6")).

#' Files sourced by load_all.R, relative to the dsa/r folder, in load order.
DSA_R_FILES <- c(
  "common/errors.R",
  "common/equality.R",
  "common/inputs.R",
  "datastructures/array/dynamic_array.R",
  "datastructures/linkedlist/linked_list.R",
  "datastructures/stack/stack.R",
  "datastructures/queue/queue.R",
  "datastructures/binarysearchtree/binary_search_tree.R",
  "algorithms/sorting/sorting.R",
  "algorithms/searching/searching.R",
  "algorithms/graph/min_heap.R",
  "algorithms/graph/graph.R",
  "algorithms/dynamicprogramming/dynamic_programming.R",
  "algorithms/twopointers/two_pointers.R"
)

local({
  # Find this file's folder: `source()` records the path in `ofile`.
  # Fall back to the working directory (e.g. when pasted into a console).
  this_file <- tryCatch(sys.frame(1)$ofile, error = function(e) NULL)
  root <- if (is.null(this_file)) getwd() else dirname(normalizePath(this_file))
  if (!requireNamespace("R6", quietly = TRUE)) stop("the R6 package is required: install.packages(\"R6\")")
  for (relative in DSA_R_FILES) {
    path <- file.path(root, relative)
    if (!file.exists(path)) stop("load_all.R: missing ", path, " (run it from the dsa/r folder?)")
    sys.source(path, envir = globalenv(), keep.source = FALSE)
  }
  # Remember the root so the test helpers can find ../fixtures.
  assign("DSA_R_ROOT", root, envir = globalenv())
})
