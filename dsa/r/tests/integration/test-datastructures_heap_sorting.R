# Integration (DS): heap sort via the heap lesson equals the sorting lessons.
# MinHeap$drain() is heap sort; it must agree with heap_sort (the in-place
# array version in algorithms/sorting/heapsort) and merge_sort. The stable
# PriorityQueue must agree with a stable sort of (priority, insertion order).
#
# Author: Animesh Kumar Dubey

test_that("MinHeap drain equals heap_sort and merge_sort on seeded random input", {
  set.seed(101)
  for (trial in 1:25) {
    xs <- sample(-100:100, sample(0:80, 1), replace = TRUE)
    h <- MinHeap$new()
    for (x in xs) h$push(x)
    drained <- as.numeric(unlist(h$drain()))
    expect_equal(drained, heap_sort(xs))
    expect_equal(drained, merge_sort(xs))
  }
})

test_that("MaxHeap built with heapify drains in reverse sorted order", {
  set.seed(102)
  for (trial in 1:25) {
    xs <- sample(-100:100, sample(1:80, 1), replace = TRUE)
    m <- MaxHeap$new()
    m$heapify(xs)
    expect_equal(as.numeric(unlist(m$drain())), rev(quick_sort(xs)))
  }
})

test_that("PriorityQueue drain is a stable sort by priority", {
  set.seed(103)
  for (trial in 1:10) {
    priorities <- sample(0:4, 60, replace = TRUE)
    pq <- PriorityQueue$new()
    for (k in seq_along(priorities)) pq$push(priorities[k], k)
    drained <- pq$drain()
    expect_equal(vapply(drained, function(e) as.numeric(e[[1]]), numeric(1)), merge_sort(priorities))
    # Within each priority the insertion order survives.
    ids <- vapply(drained, function(e) as.numeric(e[[2]]), numeric(1))
    expect_equal(ids, as.numeric(order(priorities, seq_along(priorities))))
  }
})
