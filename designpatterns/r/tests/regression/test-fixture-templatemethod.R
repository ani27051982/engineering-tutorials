# Regression: fixtures/regression/templatemethod.json.
#
# Author: Animesh Kumar Dubey

fx <- load_fixture("templatemethod")

for (case in fx$cases) {
  test_that(sprintf("templatemethod fixture: %s", case$name), {
    run <- function() create_exporter(case$format, case$columns)$export(case$rows)
    if (identical(case$expected, "error")) {
      expect_error(run(), class = "export_error")
    } else {
      out <- run()
      expect_identical(out$lines, as.character(unlist(case$expected$lines)))
      expect_identical(out$steps, as.character(unlist(case$expected$steps)))
    }
  })
}
