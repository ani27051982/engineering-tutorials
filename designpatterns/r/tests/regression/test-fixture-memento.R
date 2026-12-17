# Regression: fixtures/regression/memento.json (operation scripts on one
# Editor plus one History of `max_history` snapshots).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("memento")

memento_errors <- c("invalid_position_error", "invalid_count_error", "foreign_snapshot_error",
                    "empty_history_error")

for (case in fx$cases) {
  test_that(sprintf("memento fixture: %s", case$name), {
    editor <- Editor$new()
    history <- History$new(case$max_history)
    attempt <- function(expr) {
      tryCatch({ expr; NULL }, error = function(e) {
        if (inherits(e, memento_errors)) "error" else stop(e)
      })
    }
    results <- list()
    for (op in case$ops) {
      value <- switch(op[[1]],
        type = attempt(editor$type(op[[2]])),
        move = attempt(editor$move_to(op[[2]])),
        backspace = attempt(editor$backspace(op[[2]])),
        save = { history$push(editor$save()); history$size() },
        undo = attempt(editor$restore(history$pop())),
        text = editor$text(),
        cursor = editor$cursor(),
        history_size = history$size(),
        stop("unknown op ", op[[1]])
      )
      results[length(results) + 1] <- list(value)
    }
    expect_equal(results, case$expected)
  })
}
