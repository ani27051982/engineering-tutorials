# Unit tests: datastructures/linkedlist (DoublyLinkedList)
#
# Author: Animesh Kumar Dubey

test_that("a new doubly linked list is empty", {
  lst <- DoublyLinkedList$new()
  expect_equal(lst$size(), 0)
  expect_equal(lst$to_list(), list())
  expect_equal(lst$to_list_reverse(), list())
  expect_equal(lst$find(1), -1)
  expect_false(lst$remove(1))
})

test_that("pushes and pops work at both ends", {
  lst <- DoublyLinkedList$new()
  lst$push_back(2); lst$push_front(1); lst$push_back(3)
  expect_equal(lst$to_list(), list(1, 2, 3))
  expect_equal(lst$to_list_reverse(), list(3, 2, 1))
  expect_equal(lst$peek_front(), 1)
  expect_equal(lst$peek_back(), 3)
  expect_equal(lst$pop_back(), 3)
  expect_equal(lst$pop_front(), 1)
  expect_equal(lst$to_list(), list(2))
  expect_equal(lst$size(), 1)
})

test_that("pop and peek on an empty list signal tutorial_empty_error", {
  lst <- DoublyLinkedList$new()
  for (op in c("pop_front", "pop_back", "peek_front", "peek_back")) {
    expect_error(lst[[op]](), class = "tutorial_empty_error")
  }
})

test_that("get, insert and remove_at use 0-based positions from either end", {
  lst <- DoublyLinkedList$new()
  for (x in 1:6) lst$push_back(x * 10)
  expect_equal(lst$get(0), 10)
  expect_equal(lst$get(4), 50)            # walks from the tail
  lst$insert(6, 70)                       # i == size appends
  lst$insert(0, 0)
  lst$insert(5, 45)                       # middle, nearer the tail
  expect_equal(unlist(lst$to_list()), c(0, 10, 20, 30, 40, 45, 50, 60, 70))
  expect_equal(unlist(lst$to_list_reverse()), rev(c(0, 10, 20, 30, 40, 45, 50, 60, 70)))
  expect_equal(lst$remove_at(5), 45)
  expect_equal(lst$remove_at(0), 0)
  expect_equal(lst$remove_at(lst$size() - 1), 70)
  expect_equal(unlist(lst$to_list_reverse()), c(60, 50, 40, 30, 20, 10))
})

test_that("bad positions are rejected and change nothing", {
  lst <- DoublyLinkedList$new()
  lst$push_back(1); lst$push_back(2)
  expect_error(lst$get(2), class = "tutorial_index_error")
  expect_error(lst$get(-1), class = "tutorial_index_error")
  expect_error(lst$insert(3, 9), class = "tutorial_index_error")
  expect_error(lst$insert(-1, 9), class = "tutorial_index_error")
  expect_error(lst$remove_at(2), class = "tutorial_index_error")
  expect_error(lst$get(0.5), class = "tutorial_value_error")
  expect_equal(lst$to_list(), list(1, 2))
})

test_that("find and remove act on the first occurrence", {
  lst <- DoublyLinkedList$new()
  for (x in c(1, 2, 1, 3)) lst$push_back(x)
  expect_equal(lst$find(1), 0)
  expect_equal(lst$find(3), 3)
  expect_equal(lst$find(1L), 0)           # 1L equals 1
  expect_true(lst$remove(1))
  expect_equal(unlist(lst$to_list()), c(2, 1, 3))
  expect_true(lst$remove(3))              # the tail: tail moves back
  expect_equal(lst$peek_back(), 1)
  expect_equal(unlist(lst$to_list_reverse()), c(1, 2))
  expect_false(lst$remove(42))
})

test_that("reverse swaps every link and both ends", {
  lst <- DoublyLinkedList$new()
  lst$reverse()                           # empty: no-op
  expect_equal(lst$size(), 0)
  for (x in 1:4) lst$push_back(x)
  lst$reverse()
  expect_equal(unlist(lst$to_list()), 4:1)
  expect_equal(unlist(lst$to_list_reverse()), 1:4)
  expect_equal(lst$peek_front(), 4)
  lst$push_back(0)
  expect_equal(unlist(lst$to_list()), c(4, 3, 2, 1, 0))
})

test_that("values of any type, including NULL, can be stored", {
  lst <- DoublyLinkedList$new()
  lst$push_back("a"); lst$push_back(NULL); lst$push_back(list(1, 2))
  expect_equal(lst$size(), 3)
  expect_null(lst$get(1))
  expect_equal(lst$find(NULL), 1)
  expect_equal(lst$pop_back(), list(1, 2))
})
