# Integration 4b: linked list -> dynamic array -> merge_sort round trip.
#
# Author: Animesh Kumar Dubey

test_that("linked list -> dynamic array -> merge_sort round trip", {
  set.seed(21)
  xs <- sample(-50:50, 23, replace = TRUE)
  lst <- LinkedList$new()
  for (x in xs) lst$push_back(x)

  arr <- DynamicArray$new()
  for (value in lst$to_list()) arr$push(value)
  expect_equal(arr$size(), lst$size())
  expect_equal(arr$capacity(), 32)  # 4 -> 8 -> 16 -> 32 for 23 elements

  sorted <- merge_sort(arr$to_list())
  expect_equal(sorted, as.numeric(sort(xs)))

  # And back again: rebuild a linked list from the sorted values.
  back <- LinkedList$new()
  for (x in sorted) back$push_back(x)
  expect_equal(unlist(back$to_list()), sorted)
  back$reverse()
  expect_equal(unlist(back$to_list()), rev(sorted))
})
