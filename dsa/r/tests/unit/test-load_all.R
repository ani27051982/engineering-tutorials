# Unit tests: load_all.R (discovery order and the unique-name rule)
#
# Author: Animesh Kumar Dubey

test_that("load_all.R sources common, data structures, graphutil, then algorithms", {
  files <- dsa_r_source_files(DSA_R_ROOT)
  area <- sub("/.*", "", files)
  area[startsWith(files, "algorithms/graphutil/")] <- "graphutil"
  # Each area appears as one contiguous block, in this order.
  expect_equal(rle(area)$values, c("common", "datastructures", "graphutil", "algorithms"))
  expect_true("algorithms/graphtraversal/bfs/bfs.R" %in% files)
  expect_equal(anyDuplicated(files), 0L)
})

test_that("no two lesson files define the same top-level name", {
  clashes <- dsa_r_check_unique_names(DSA_R_ROOT)
  # On failure the label lists each clashing name with the files defining it.
  expect_length(clashes, 0)
  expect_identical(clashes, character(0), label = paste(names(clashes), clashes, sep = ": ", collapse = "; "))
})
