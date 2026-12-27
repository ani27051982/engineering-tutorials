# Iterator: walk a collection without knowing how it is stored.
#
#   * Iterator is the interface: has_next() never advances; next_item()
#     returns the next element or raises `iterator_exhausted_error`
#     (`next` is a reserved word in R, hence next_item).
#   * ForwardIterator / ReverseIterator walk a list (R copies it on
#     assignment, so later changes to the caller's list never leak in).
#   * FilterIterator wraps any iterator and yields only matching elements.
#   * Playlist is the aggregate: it hands out iterators, never its list.
#   * PaginatedIterator walks a fake paged web API (PagedSongApi), fetching a
#     page only when it needs the next song.
#
# Rules: fixtures/regression/iterator.json, contract designpatterns/contracts/gof2.md.
#
# Author: Animesh Kumar Dubey

#' Raise the "no element left" condition.
#' @param what Which iterator, for the message.
iterator_exhausted <- function(what) {
  stop(errorCondition(sprintf("%s is exhausted", what), class = "iterator_exhausted_error"))
}

#' Iterator interface.
Iterator <- R6::R6Class(
  "Iterator",
  public = list(
    #' @description Would next_item() return an element? Never advances.
    #' @return Logical.
    has_next = function() stop("has_next() is abstract"),
    #' @description Return the next element and advance.
    #' @return The element; raises `iterator_exhausted_error` at the end.
    next_item = function() stop("next_item() is abstract")
  )
)

#' Drain an iterator into a list (next_item() until has_next() is FALSE).
#' @param it An Iterator.
#' @return A list of the remaining elements.
collect_items <- function(it) {
  out <- list()
  # list(...) keeps a NULL element: out[[n]] <- NULL would add nothing.
  while (it$has_next()) out <- c(out, list(it$next_item()))
  out
}

#' Walks a list from the first element to the last.
ForwardIterator <- R6::R6Class(
  "ForwardIterator",
  inherit = Iterator,
  public = list(
    #' @description Iterate over `items` (a list; R copies it).
    #' @param items List of elements.
    initialize = function(items) private$items <- as.list(items),
    #' @description Is an element left?
    #' @return Logical.
    has_next = function() private$pos <= length(private$items),
    #' @description Next element.
    #' @return The element.
    next_item = function() {
      if (!self$has_next()) iterator_exhausted("forward iterator")
      item <- private$items[[private$pos]]
      private$pos <- private$pos + 1
      item
    }
  ),
  private = list(items = NULL, pos = 1) # pos = index of the next element (1-based)
)

#' Walks a list from the last element to the first.
ReverseIterator <- R6::R6Class(
  "ReverseIterator",
  inherit = Iterator,
  public = list(
    #' @description Iterate over `items` backwards.
    #' @param items List of elements.
    initialize = function(items) {
      private$items <- as.list(items)
      # Start AT the last element (length), not one past it; the walk ends
      # after index 1, so the first element is included.
      private$pos <- length(private$items)
    },
    #' @description Is an element left?
    #' @return Logical.
    has_next = function() private$pos >= 1,
    #' @description Next element, walking backwards.
    #' @return The element.
    next_item = function() {
      if (!self$has_next()) iterator_exhausted("reverse iterator")
      item <- private$items[[private$pos]]
      private$pos <- private$pos - 1
      item
    }
  ),
  private = list(items = NULL, pos = 0)
)

#' Yields only the elements of a source iterator that match a predicate.
#'
#' To answer has_next() it must find the next match, so it pulls from the
#' source and keeps that one element buffered until next_item() returns it.
#' Without the buffer, has_next() would swallow a match. A separate flag
#' marks the buffer as full, so a NULL element is not mistaken for "empty".
FilterIterator <- R6::R6Class(
  "FilterIterator",
  inherit = Iterator,
  public = list(
    #' @description Wrap `source`.
    #' @param source Any Iterator.
    #' @param predicate function(element) returning TRUE to keep it.
    initialize = function(source, predicate) {
      private$source <- source
      private$keep <- predicate
    },
    #' @description Look ahead (once) to the next match.
    #' @return Logical.
    has_next = function() {
      while (!private$has_buffered && private$source$has_next()) {
        candidate <- private$source$next_item()
        if (isTRUE(private$keep(candidate))) {
          private$buffered <- list(candidate) # wrapped, so NULL survives
          private$has_buffered <- TRUE
        }
      }
      private$has_buffered
    },
    #' @description Next matching element.
    #' @return The element.
    next_item = function() {
      if (!self$has_next()) iterator_exhausted("filter iterator")
      item <- private$buffered[[1]]
      private$buffered <- NULL
      private$has_buffered <- FALSE
      item
    }
  ),
  private = list(source = NULL, keep = NULL, buffered = NULL, has_buffered = FALSE)
)

#' One playlist entry.
#' @param title Song title.
#' @param genre Song genre, e.g. "jazz".
#' @return A list with `title` and `genre`.
Song <- function(title, genre) list(title = title, genre = genre)

#' The aggregate: owns songs and creates iterators over them. Every iterator
#' works on a copy taken when it is created.
Playlist <- R6::R6Class(
  "Playlist",
  public = list(
    #' @description Append a song.
    #' @param title Title.
    #' @param genre Genre.
    #' @return The new song, invisibly.
    add = function(title, genre) {
      song <- Song(title, genre)
      private$items[[length(private$items) + 1]] <- song
      invisible(song)
    },
    #' @description Number of songs.
    #' @return Integer.
    size = function() length(private$items),
    #' @description A copy of the songs (for building other sources).
    #' @return List of songs.
    songs = function() private$items,
    #' @description Songs in insertion order.
    #' @return A ForwardIterator.
    iterator = function() ForwardIterator$new(private$items),
    #' @description Songs from last to first.
    #' @return A ReverseIterator.
    reverse_iterator = function() ReverseIterator$new(private$items),
    #' @description Songs of one genre, in insertion order.
    #' @param genre Genre to keep.
    #' @return A FilterIterator.
    genre_iterator = function(genre) {
      force(genre) # capture the value now, not a lazy promise
      FilterIterator$new(self$iterator(), function(song) identical(song$genre, genre))
    }
  ),
  private = list(items = list())
)

#' One page returned by a paged source.
#' @param items List of songs.
#' @param has_more Whether a later page exists.
#' @return A list with `items` and `has_more`.
SongPage <- function(items, has_more) list(items = items, has_more = has_more)

#' A fake paged web API. fetch_count() counts calls, which is how the tests
#' prove that PaginatedIterator is lazy.
PagedSongApi <- R6::R6Class(
  "PagedSongApi",
  public = list(
    #' @description Serve `songs` in pages of `page_size`.
    #' @param songs List of songs.
    #' @param page_size Whole number >= 1, else `invalid_page_size_error`.
    initialize = function(songs, page_size) {
      if (!is.numeric(page_size) || length(page_size) != 1 || is.na(page_size) ||
          page_size != floor(page_size) || page_size < 1) {
        stop(errorCondition(sprintf("page size must be a whole number >= 1: %s", format(page_size)),
                            class = "invalid_page_size_error"))
      }
      private$items <- as.list(songs)
      private$page_size <- page_size
    },
    #' @description Fetch one page; each call is one "round trip".
    #' @param index 0-based page index; page i holds songs [i*k, (i+1)*k).
    #' @return A SongPage.
    fetch_page = function(index) {
      private$fetches <- private$fetches + 1
      n <- length(private$items)
      first <- index * private$page_size + 1          # 1-based
      last <- min((index + 1) * private$page_size, n)
      items <- if (first <= last) private$items[first:last] else list()
      SongPage(items, has_more = (index + 1) * private$page_size < n)
    },
    #' @description How many pages were fetched so far.
    #' @return Number.
    fetch_count = function() private$fetches
  ),
  private = list(items = NULL, page_size = NULL, fetches = 0)
)

#' Walks every song of a paged source. Nothing is fetched on creation; a page
#' is fetched only when a song that is not loaded yet is needed, and never
#' after a page said has_more = FALSE.
PaginatedIterator <- R6::R6Class(
  "PaginatedIterator",
  inherit = Iterator,
  public = list(
    #' @description Iterate lazily over `source` (anything with fetch_page()).
    #' @param source E.g. a PagedSongApi.
    initialize = function(source) private$source <- source,
    #' @description Is a song left? Fetches the next page if needed.
    #' @return Logical.
    has_next = function() {
      private$ensure_loaded()
      private$pos <= length(private$page)
    },
    #' @description Next song.
    #' @return A song.
    next_item = function() {
      if (!self$has_next()) iterator_exhausted("paginated iterator")
      song <- private$page[[private$pos]]
      private$pos <- private$pos + 1
      song
    }
  ),
  private = list(
    source = NULL, page = list(), pos = 1, next_page = 0, has_more = TRUE,
    ensure_loaded = function() {
      # while, not if: an empty page that still says has_more must not end the walk.
      while (private$pos > length(private$page) && private$has_more) {
        fetched <- private$source$fetch_page(private$next_page)
        private$next_page <- private$next_page + 1
        private$page <- fetched$items
        private$pos <- 1
        private$has_more <- fetched$has_more
      }
    }
  )
)

# ---- Demo: run this file as a script ---------------------------------------

#' Demo of the Iterator lesson: runs only when this file is executed.
#'
#' Walks a Playlist forwards, backwards and filtered by genre, then pages
#' through a fake API lazily with PaginatedIterator, plus the exhausted error.
#'
#' Run it from designpatterns/r (any working directory works):
#'   Rscript behavioral/iterator/iterator.R
#'
#' load_all.R, run_tests.R, source() and sys.source() all evaluate this file
#' inside a function call, so sys.nframe() is above 0 there and the block is
#' skipped; only `Rscript <file>` runs it at the top level (frame 0). The demo
#' lives in local(), so it adds no top-level names.
if (sys.nframe() == 0L) local({
  # Walk up from this script's own path to the folder holding load_all.R,
  # then load every lesson into this local scope (some lessons reuse helpers
  # from others, e.g. http_response() from apigateway.R).
  script <- grep("^--file=", commandArgs(trailingOnly = FALSE), value = TRUE)
  dir <- if (length(script)) dirname(normalizePath(sub("^--file=", "", script[[1]]))) else getwd()
  while (!file.exists(file.path(dir, "load_all.R"))) {
    if (dirname(dir) == dir) stop("load_all.R not found above this script")
    dir <- dirname(dir)
  }
  source(file.path(dir, "load_all.R"), local = environment())
  # Print one "step -> result" line; catch an error and print it instead.
  show <- function(step, value) {
    text <- vapply(as.list(value), function(v) paste(format(v, scientific = FALSE, trim = TRUE), collapse = " "), "")
    cat(step, " -> ", if (length(text)) paste(text, collapse = ", ") else "(none)", "\n", sep = "")
  }
  attempt <- function(expr) tryCatch(expr, error = function(e) paste("error:", conditionMessage(e)))

  cat("== Iterator ==\n")
  playlist <- Playlist$new()
  playlist$add("Blue Train", "jazz"); playlist$add("Paranoid", "rock")
  playlist$add("So What", "jazz"); playlist$add("Hey Jude", "rock")
  titles <- function(it) vapply(collect_items(it), function(s) s$title, character(1))
  show("iterator()", titles(playlist$iterator()))
  show("reverse_iterator()", titles(playlist$reverse_iterator()))
  show("genre_iterator('jazz')", titles(playlist$genre_iterator("jazz")))
  show("genre_iterator('pop') (none)", length(titles(playlist$genre_iterator("pop"))))
  # has_next() never advances: calling it twice still yields the first song.
  it <- playlist$iterator()
  it$has_next(); it$has_next()
  show("has_next() twice, then next_item()$title", it$next_item()$title)
  # PaginatedIterator fetches a page only when the current one is used up.
  api <- PagedSongApi$new(playlist$songs(), page_size = 3)
  paged <- PaginatedIterator$new(api)
  show("paged: first next_item(), pages fetched so far", c(paged$next_item()$title, api$fetch_count()))
  show("paged: the rest, pages fetched in total", c(titles(paged), api$fetch_count()))
  show("next_item() on an exhausted iterator", attempt(paged$next_item()))
  show("PagedSongApi$new(list(), 0)", attempt(PagedSongApi$new(list(), 0)))
})
