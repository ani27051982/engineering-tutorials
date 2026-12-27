# Unit tests: Iterator (playlist iterators and a lazily paged API).
#
# Author: Animesh Kumar Dubey

#' A playlist with two genres.
mixed_playlist <- function() {
  p <- Playlist$new()
  p$add("Blue Train", "jazz")
  p$add("Paranoid", "rock")
  p$add("So What", "jazz")
  p$add("Back in Black", "rock")
  p
}

#' Titles of every remaining song.
titles_of <- function(it) vapply(collect_items(it), function(s) s$title, character(1))

#' n songs called "Track i".
tracks <- function(n) lapply(seq_len(n), function(i) Song(paste("Track", i), "pop"))

test_that("forward and reverse visit every song", {
  p <- mixed_playlist()
  expect_equal(p$size(), 4)
  expect_equal(titles_of(p$iterator()), c("Blue Train", "Paranoid", "So What", "Back in Black"))
  expect_equal(titles_of(p$reverse_iterator()), c("Back in Black", "So What", "Paranoid", "Blue Train"))
})

test_that("next_item on an exhausted iterator is an error and changes nothing", {
  it <- ForwardIterator$new(list(1))
  expect_equal(it$next_item(), 1)
  expect_error(it$next_item(), class = "iterator_exhausted_error")
  expect_error(it$next_item(), class = "iterator_exhausted_error")
  expect_false(it$has_next())
  rev <- ReverseIterator$new(list())
  expect_false(rev$has_next())
  expect_error(rev$next_item(), class = "iterator_exhausted_error")
})

test_that("has_next never advances", {
  it <- mixed_playlist()$genre_iterator("rock")
  for (i in 1:3) expect_true(it$has_next())
  expect_equal(it$next_item()$title, "Paranoid")
  expect_true(it$has_next())
  expect_equal(it$next_item()$title, "Back in Black")
  expect_false(it$has_next())
  expect_error(it$next_item(), class = "iterator_exhausted_error")
})

test_that("a filter with no match is empty", {
  it <- mixed_playlist()$genre_iterator("classical")
  expect_false(it$has_next())
  expect_error(it$next_item(), class = "iterator_exhausted_error")
})

test_that("a filter wraps any iterator and keeps NULL elements", {
  evens <- FilterIterator$new(ReverseIterator$new(list(1, 2, 3, 4)), function(n) n %% 2 == 0)
  expect_equal(collect_items(evens), list(4, 2))
  with_null <- FilterIterator$new(ForwardIterator$new(list(NULL, "x")), function(v) TRUE)
  expect_true(with_null$has_next())
  expect_null(with_null$next_item())
  expect_equal(with_null$next_item(), "x")
})

test_that("iterators work on a snapshot of the playlist", {
  p <- mixed_playlist()
  it <- p$iterator()
  p$add("Late Arrival", "rock")
  expect_length(collect_items(it), 4)
  expect_equal(p$size(), 5)
})

test_that("the paged API validates its page size and serves slices", {
  expect_error(PagedSongApi$new(tracks(3), 0), class = "invalid_page_size_error")
  expect_error(PagedSongApi$new(tracks(3), 1.5), class = "invalid_page_size_error")
  api <- PagedSongApi$new(tracks(5), 2)
  page <- api$fetch_page(2)
  expect_equal(page$items, list(Song("Track 5", "pop")))
  expect_false(page$has_more)
  expect_true(api$fetch_page(0)$has_more)
  expect_length(api$fetch_page(9)$items, 0)
  expect_equal(api$fetch_count(), 3)
})

test_that("the paginated iterator fetches lazily", {
  api <- PagedSongApi$new(tracks(5), 2)
  it <- PaginatedIterator$new(api)
  expect_equal(api$fetch_count(), 0)
  expect_true(it$has_next())
  expect_equal(api$fetch_count(), 1)
  it$next_item()
  it$next_item()
  expect_equal(api$fetch_count(), 1)
  expect_true(it$has_next())
  expect_equal(api$fetch_count(), 2)
  expect_length(collect_items(it), 3)
  expect_equal(api$fetch_count(), 3)
  expect_error(it$next_item(), class = "iterator_exhausted_error")
  expect_equal(api$fetch_count(), 3)
})

test_that("exact pages cost no extra fetch and an empty API costs one", {
  four <- PagedSongApi$new(tracks(4), 2)
  expect_length(collect_items(PaginatedIterator$new(four)), 4)
  expect_equal(four$fetch_count(), 2)
  empty <- PagedSongApi$new(list(), 3)
  it <- PaginatedIterator$new(empty)
  expect_false(it$has_next())
  expect_false(it$has_next())
  expect_equal(empty$fetch_count(), 1)
})

test_that("an empty page that says has_more does not end the walk", {
  source <- R6::R6Class("Gappy", public = list(
    calls = 0,
    fetch_page = function(index) {
      self$calls <- self$calls + 1
      if (index == 0) SongPage(list(), TRUE) else SongPage(list(Song("Found", "pop")), FALSE)
    }
  ))$new()
  expect_equal(titles_of(PaginatedIterator$new(source)), "Found")
  expect_equal(source$calls, 2)
})

test_that("a NULL element is not lost on the way", {
  it <- FilterIterator$new(ForwardIterator$new(list(1, NULL, 3)), function(x) is.null(x) || x > 1)
  expect_equal(collect_items(it), list(NULL, 3))
})
