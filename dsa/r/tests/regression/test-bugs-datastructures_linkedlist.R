# Regression: named bugs in the doubly and circular linked lists
# (contract: dsa/contracts/datastructures.md, sections 1 and 2).
#
# Author: Animesh Kumar Dubey

test_that("doubly_pop_last_node_clears_both_head_and_tail", {
  # Bug: popping the only node resets head but not tail (or vice versa), so
  # to_list_reverse() still shows it and the next push links to a ghost.
  lst <- DoublyLinkedList$new()
  lst$push_back(1)
  expect_equal(lst$pop_front(), 1)
  expect_equal(lst$to_list(), list())
  expect_equal(lst$to_list_reverse(), list())
  lst$push_front(2)
  expect_equal(lst$pop_back(), 2)
  expect_equal(lst$to_list_reverse(), list())
  lst$push_back(3)
  expect_equal(lst$to_list_reverse(), list(3))
})

test_that("doubly_insert_middle_fixes_both_back_links", {
  # Bug: insert() forgets `after$prev_node <- node`; to_list() looks right
  # but walking back from the tail skips the new node.
  lst <- DoublyLinkedList$new()
  for (x in c(1, 2, 4, 5)) lst$push_back(x)
  lst$insert(2, 3)
  expect_equal(unlist(lst$to_list()), 1:5)
  expect_equal(unlist(lst$to_list_reverse()), 5:1)
  expect_equal(lst$get(3), 4)   # nearer the tail: walks prev links through the new node
})

test_that("doubly_reverse_swaps_head_and_tail", {
  # Bug: reverse() swaps every node's links but leaves head and tail alone.
  lst <- DoublyLinkedList$new()
  for (x in 1:3) lst$push_back(x)
  lst$reverse()
  expect_equal(lst$peek_front(), 3)
  expect_equal(lst$peek_back(), 1)
  expect_equal(unlist(lst$to_list_reverse()), 1:3)
})

test_that("circular_remove_tail_moves_tail_back", {
  # Bug: removing the tail node leaves `tail` on the detached node, so
  # peek_back() and push_back() use a node that is no longer in the ring.
  ring <- CircularLinkedList$new()
  for (x in 1:3) ring$push_back(x)
  expect_true(ring$remove(3))
  expect_equal(ring$peek_back(), 2)
  ring$push_back(4)
  expect_equal(unlist(ring$to_list()), c(1, 2, 4))
})

test_that("circular_single_node_points_to_itself", {
  ring <- CircularLinkedList$new()
  ring$push_back(7)
  expect_equal(unlist(ring$cycle(3)), c(7, 7, 7))
  expect_equal(ring$pop_front(), 7)
  expect_error(ring$peek_back(), class = "tutorial_empty_error")   # tail is NULL again
  ring$push_front(8)
  expect_equal(unlist(ring$cycle(2)), c(8, 8))
})

test_that("circular_rotate_uses_k_mod_size", {
  ring <- CircularLinkedList$new()
  for (x in 1:5) ring$push_back(x)
  ring$rotate(13)                          # same as rotate(3)
  expect_equal(unlist(ring$to_list()), c(4, 5, 1, 2, 3))
  # A huge k must not mean a huge loop: k mod 5 = 0 steps.
  elapsed <- system.time(ring$rotate(5e8))[["elapsed"]]
  expect_lt(elapsed, 1)
  expect_equal(unlist(ring$to_list()), c(4, 5, 1, 2, 3))
})
