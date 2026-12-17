# Regression: fixtures/regression/composite.json. A table name -> node per
# case; a later dir/file op with the same name only replaces the table entry.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("composite")

# JSON lists of strings arrive as lists; compare them as character vectors.
as_strings <- function(x) if (is.list(x)) as.character(unlist(x)) else x

for (case in fx$cases) {
  test_that(sprintf("composite fixture: %s", case$name), {
    nodes <- list()
    node_op <- function(op) {
      kind <- op[[1]]
      tryCatch(switch(kind,
        dir = {
          nodes[[op[[2]]]] <<- Directory$new(op[[2]])
          NULL
        },
        file = {
          nodes[[op[[2]]]] <<- File$new(op[[2]], op[[3]])
          NULL
        },
        add = {
          nodes[[op[[2]]]]$add(nodes[[op[[3]]]])
          NULL
        },
        size = nodes[[op[[2]]]]$size(),
        file_count = nodes[[op[[2]]]]$file_count(),
        find = nodes[[op[[2]]]]$find_by_extension(op[[3]]),
        listing = nodes[[op[[2]]]]$listing(),
        stop("unknown op ", kind)
      ),
      invalid_node_error = function(e) "error",
      not_a_directory_error = function(e) "error",
      tree_error = function(e) "error")
    }
    for (i in seq_along(case$ops)) {
      op <- case$ops[[i]]
      want <- case$expected[[i]]
      got <- node_op(op)
      if (op[[1]] %in% c("find", "listing")) {
        expect_equal(got, as_strings(want), info = sprintf("op %d", i))
      } else {
        expect_equal(got, want, info = sprintf("op %d", i))
      }
    }
  })
}
