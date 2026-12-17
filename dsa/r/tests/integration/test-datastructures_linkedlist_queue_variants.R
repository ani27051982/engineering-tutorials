# Integration (DS): the three double-ended containers (Deque on a circular
# buffer, DoublyLinkedList, and CircularLinkedList for the operations it
# has) behave identically on seeded random operation sequences.
#
# Author: Animesh Kumar Dubey

test_that("Deque and DoublyLinkedList agree on random pushes and pops at both ends", {
  set.seed(701)
  d <- Deque$new()
  lst <- DoublyLinkedList$new()
  for (step in 1:1500) {
    op <- sample(4, 1)
    if (op == 1) { d$push_front(step); lst$push_front(step) }
    if (op == 2) { d$push_back(step); lst$push_back(step) }
    if (op == 3 && d$size() > 0) expect_equal(d$pop_front(), lst$pop_front())
    if (op == 4 && d$size() > 0) expect_equal(d$pop_back(), lst$pop_back())
    expect_equal(d$size(), lst$size())
  }
  expect_equal(d$to_list(), lst$to_list())
  expect_equal(rev(d$to_list()), lst$to_list_reverse())
})

test_that("CircularLinkedList agrees with Deque on push_front, push_back and pop_front", {
  set.seed(702)
  d <- Deque$new()
  ring <- CircularLinkedList$new()
  for (step in 1:1000) {
    op <- sample(3, 1)
    if (op == 1) { d$push_front(step); ring$push_front(step) }
    if (op == 2) { d$push_back(step); ring$push_back(step) }
    if (op == 3 && d$size() > 0) expect_equal(ring$pop_front(), d$pop_front())
    if (d$size() > 0) expect_equal(ring$peek_back(), d$peek_back())
  }
  expect_equal(ring$to_list(), d$to_list())
  # rotate(k) on the ring = k times (pop_front then push_back) on the deque.
  ring$rotate(3)
  for (k in 1:3) if (d$size() > 0) d$push_back(d$pop_front())
  expect_equal(ring$to_list(), d$to_list())
})
