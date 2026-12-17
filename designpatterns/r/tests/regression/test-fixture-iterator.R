# Regression: fixtures/regression/iterator.json (operation scripts on one iterator).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("iterator")

for (case in fx$cases) {
  test_that(sprintf("iterator fixture: %s", case$name), {
    playlist <- Playlist$new()
    for (s in case$songs) playlist$add(s$title, s$genre)
    spec <- case$iterator
    api <- NULL
    it <- switch(spec$kind,
      forward = playlist$iterator(),
      reverse = playlist$reverse_iterator(),
      genre = playlist$genre_iterator(spec$genre),
      paged = {
        api <- PagedSongApi$new(playlist$songs(), spec$page_size)
        PaginatedIterator$new(api)
      },
      stop("unknown iterator kind ", spec$kind)
    )
    actual <- lapply(case$ops, function(op) {
      switch(op[[1]],
        has_next = it$has_next(),
        `next` = tryCatch(it$next_item()$title, iterator_exhausted_error = function(e) "error"),
        drain = lapply(collect_items(it), function(s) s$title),
        fetches = api$fetch_count(),
        stop("unknown op ", op[[1]])
      )
    })
    expect_equal(actual, case$expected)
  })
}
