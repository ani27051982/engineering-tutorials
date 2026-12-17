# Integration 1: every existing sort's output feeds binary_search and lower_bound,
# which must find every element at its leftmost position. (A new sort adds its
# own integration file instead of editing this list.)
#
# Author: Animesh Kumar Dubey

sorters <- list(insertion_sort = insertion_sort, merge_sort = merge_sort,
                quick_sort = quick_sort, heap_sort = heap_sort, counting_sort = counting_sort)

test_that("sorted output supports binary_search and lower_bound for every element", {
  set.seed(2024)
  for (trial in 1:10) {
    xs <- sample(-20:20, 30, replace = TRUE)
    for (name in names(sorters)) {
      sorted <- sorters[[name]](xs)
      # base R's 1-based match() finds the leftmost copy; shift it to 0-based.
      leftmost <- match(xs, sorted) - 1
      found <- vapply(xs, function(x) binary_search(sorted, x), numeric(1))
      bounds <- vapply(xs, function(x) lower_bound(sorted, x), numeric(1))
      expect_equal(found, leftmost, label = paste(name, "+ binary_search"))
      expect_equal(bounds, leftmost, label = paste(name, "+ lower_bound"))
      # A value that is absent must not be "found".
      expect_equal(binary_search(sorted, 999), -1)
      expect_equal(lower_bound(sorted, 999), length(sorted))
    }
  }
})
