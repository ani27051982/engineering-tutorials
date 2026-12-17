# Named regressions for chainofresponsibility, iterator, mediator and memento.
# Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

test_that("bug: chain limit must be inclusive (exact limit must not be escalated)", {
  chain <- default_chain()
  expect_equal(chain$approve(100000)$approved_by, "TeamLead")
  expect_equal(chain$approve(500000)$approved_by, "Manager")
  expect_equal(chain$approve(2000000)$approved_by, "Director")
})

test_that("bug: a rejection must still report every handler walked", {
  r <- default_chain()$approve(1e12)
  expect_equal(r$approved_by, REJECTED)
  expect_equal(r$path, c("TeamLead", "Manager", "Director"))
})

test_that("bug: filter has_next must not consume a match", {
  p <- Playlist$new()
  p$add("A", "rock")
  p$add("B", "jazz")
  p$add("C", "rock")
  it <- p$genre_iterator("rock")
  for (i in 1:5) expect_true(it$has_next())
  expect_equal(vapply(collect_items(it), function(s) s$title, character(1)), c("A", "C"))
})

test_that("bug: reverse iterator must include the first element", {
  expect_equal(collect_items(ReverseIterator$new(list(1, 2, 3))), list(3, 2, 1))
  expect_equal(collect_items(ReverseIterator$new(list(7))), list(7))
})

test_that("bug: genre_iterator must capture its genre, not a lazy promise", {
  # Without force(genre), iterators built in a loop could all see the
  # loop's final value once the promise is evaluated.
  p <- Playlist$new()
  p$add("A", "rock")
  p$add("B", "jazz")
  its <- list()
  for (g in c("rock", "jazz")) its[[g]] <- p$genre_iterator(g)
  expect_equal(its$rock$next_item()$title, "A")
  expect_equal(its$jazz$next_item()$title, "B")
})

test_that("bug: paginated iterator must not fetch eagerly or past the end", {
  api <- PagedSongApi$new(lapply(1:4, function(i) Song(paste0("T", i), "pop")), 2)
  it <- PaginatedIterator$new(api)
  expect_equal(api$fetch_count(), 0)
  expect_length(collect_items(it), 4)
  expect_false(it$has_next())
  expect_error(it$next_item(), class = "iterator_exhausted_error")
  expect_equal(api$fetch_count(), 2)
})

test_that("bug: broadcast must not echo to the sender", {
  room <- ChatRoom$new()
  alice <- User$new("alice", room)
  bob <- User$new("bob", room)
  room$join(alice)
  room$join(bob)
  expect_equal(alice$send("hi"), 1)
  expect_length(alice$received(), 0)
})

test_that("bug: history overflow must drop the oldest snapshot, not the newest", {
  e <- Editor$new()
  h <- History$new(2)
  for (s in c("a", "b", "c")) {
    e$type(s)
    h$push(e$save())
  }
  e$restore(h$pop())
  expect_equal(e$text(), "abc")
  e$restore(h$pop())
  expect_equal(e$text(), "ab")
  expect_error(h$pop(), class = "empty_history_error")
})

test_that("bug: a snapshot must not change when the editor changes", {
  e <- Editor$new()
  e$type("draft")
  snap <- e$save()
  e$move_to(0)
  e$type(">> ")
  e$backspace(2)
  e$restore(snap)
  expect_equal(e$text(), "draft")
  expect_equal(e$cursor(), 5)
})
