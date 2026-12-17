# Regression: fixtures/regression/flyweight.json. One fresh Forest per case.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("flyweight")

test_that("flyweight fixture: cost model constants", {
  expect_equal(COORDINATE_BYTES, fx$coordinate_bytes)
  expect_equal(REFERENCE_BYTES, fx$reference_bytes)
})

for (case in fx$cases) {
  test_that(sprintf("flyweight fixture: %s", case$name), {
    forest <- Forest$new()
    for (i in seq_along(case$ops)) {
      op <- case$ops[[i]]
      want <- case$expected[[i]]
      got <- switch(op[[1]],
        plant = tryCatch({
          forest$plant_tree(op[[2]], op[[3]], op[[4]], op[[5]], op[[6]])
          NULL
        }, blank_field_error = function(e) "error"),
        tree_count = forest$tree_count(),
        type_count = forest$type_count(),
        draw = forest$draw(),
        memory = unname(unlist(forest$memory_estimate())),
        stop("unknown op ", op[[1]])
      )
      # JSON arrays arrive as lists: compare their contents as vectors.
      if (is.list(want)) want <- if (length(want) == 0) vector(mode(got), 0) else unlist(want)
      expect_equal(got, want, info = sprintf("op %d %s", i, op[[1]]))
    }
  })
}
