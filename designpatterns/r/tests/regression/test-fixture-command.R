# Regression: fixtures/regression/command.json (expected[i] = text after op i).
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("command")

for (case in fx$cases) {
  test_that(sprintf("command fixture: %s", case$name), {
    editor <- TextEditor$new()
    history <- CommandHistory$new()
    out <- character()
    for (op in case$ops) {
      switch(op[[1]],
        append = history$execute(AppendCommand$new(editor, op[[2]])),
        delete = history$execute(DeleteCommand$new(editor, op[[2]])),
        undo = history$undo(),
        redo = history$redo(),
        stop("unknown op ", op[[1]])
      )
      out <- c(out, editor$text)
    }
    expect_equal(out, unlist(case$expected))
  })
}
