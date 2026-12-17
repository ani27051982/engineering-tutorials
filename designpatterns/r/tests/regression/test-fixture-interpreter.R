# Regression: fixtures/regression/interpreter.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("interpreter")

for (case in fx$cases) {
  test_that(sprintf("interpreter fixture: %s", case$name), {
    ctx <- lapply(case$variables, as.numeric)
    for (i in seq_along(case$inputs)) {
      source <- case$inputs[[i]]
      want <- case$expected[[i]]
      if (identical(want, "error")) {
        expect_error(parse_expression(source), class = "expression_syntax_error", info = source)
        next
      }
      tree <- parse_expression(source)
      expect_identical(tree$to_string(), want$canonical, info = source)
      # The canonical text parses back to the same canonical text.
      expect_identical(parse_expression(want$canonical)$to_string(), want$canonical, info = source)
      if (identical(want$value, "error")) {
        expect_error(tree$evaluate(ctx), class = "expression_error", info = source)
      } else {
        expect_identical(tree$evaluate(ctx), as.numeric(want$value), info = source)
      }
    }
  })
}
