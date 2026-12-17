# Integration: all 11 sorting lessons agree with each other on seeded random
# inputs, and the six stable sorts' `*_by_key` variants agree on records.
#
# Author: Animesh Kumar Dubey

core_all_sorts <- list(
  bubble_sort = bubble_sort, selection_sort = selection_sort, insertion_sort = insertion_sort,
  merge_sort = merge_sort, quick_sort = quick_sort, heap_sort = heap_sort,
  counting_sort = counting_sort, radix_sort = radix_sort, bucket_sort = bucket_sort,
  shell_sort = shell_sort, tim_sort = tim_sort
)

test_that("all 11 sorts give the same output on seeded random inputs", {
  set.seed(2024)
  for (trial in 1:40) {
    n <- sample(c(0:10, 31:34, 64, 100, 150), 1)
    xs <- sample(-500:500, n, replace = TRUE)
    reference <- merge_sort(xs)
    for (name in names(core_all_sorts)) {
      expect_equal(core_all_sorts[[name]](xs), reference, label = sprintf("%s, trial %d", name, trial))
    }
  }
})

test_that("all sorts except counting_sort agree on wide-range values", {
  set.seed(7)
  for (trial in 1:10) {
    xs <- sample.int(2e9 + 1, 60) - 1e9 - 1  # distinct values in [-1e9, 1e9]
    reference <- tim_sort(xs)
    for (name in setdiff(names(core_all_sorts), "counting_sort")) {
      expect_equal(core_all_sorts[[name]](xs), reference, label = name)
    }
  }
})

test_that("the six stable sorts give identical record orders", {
  stable <- list(bubble_sort_by_key, insertion_sort_by_key, merge_sort_by_key,
                 counting_sort_by_key, radix_sort_by_key, tim_sort_by_key)
  set.seed(99)
  for (trial in 1:15) {
    keys <- sample(-5:5, sample(0:120, 1), replace = TRUE)
    records <- lapply(seq_along(keys), function(i) list(keys[i], sprintf("t%03d", i)))
    reference <- merge_sort_by_key(records)
    for (sort_by_key in stable) expect_identical(sort_by_key(records), reference)
    # And the keys come out sorted, matching the numeric sorts.
    expect_equal(vapply(reference, function(r) as.numeric(r[[1]]), numeric(1)), merge_sort(keys))
  }
})
