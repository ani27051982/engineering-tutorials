# Every lesson file ends with a demo block guarded by `if (sys.nframe() == 0L)`:
# `Rscript <category>/<pattern>/<pattern>.R` runs it, while load_all.R,
# run_tests.R, source() and sys.source() skip it. These tests make sure each
# lesson folder has such a demo, that loading a lesson never runs it, and that
# running one as a script works from any working directory.
#
# Author: Animesh Kumar Dubey

test_that("every lesson folder has exactly one guarded demo, in its primary file", {
  guard <- "if (sys.nframe() == 0L)"
  categories <- file.path(DESIGN_PATTERNS_ROOT, c("creational", "structural", "behavioral", "microservices"))
  lesson_dirs <- list.dirs(categories, recursive = FALSE)
  sources <- list.files(categories, pattern = "\\.R$", recursive = TRUE, full.names = TRUE)
  guarded <- Filter(function(f) any(grepl(guard, readLines(f, warn = FALSE), fixed = TRUE)), sources)
  # A new lesson without a demo (or a second demo in one folder) fails here.
  expect_equal(length(guarded), length(lesson_dirs))
  primary <- file.path(lesson_dirs, paste0(basename(lesson_dirs), ".R"))
  expect_setequal(normalizePath(guarded), normalizePath(primary))
  # load_all.R must list every lesson, so `make test` covers each demo's file.
  expect_setequal(normalizePath(file.path(DESIGN_PATTERNS_ROOT, DESIGN_PATTERN_FILES)), normalizePath(primary))
})

test_that("source() and sys.source() define a lesson without running its demo", {
  for (f in file.path(DESIGN_PATTERNS_ROOT, DESIGN_PATTERN_FILES)) {
    out <- capture.output(sys.source(f, envir = new.env(parent = globalenv())))
    expect_identical(out, character(0), info = f)
  }
  out <- capture.output(source(file.path(DESIGN_PATTERNS_ROOT, "creational", "singleton", "singleton.R"),
                               local = new.env(parent = globalenv())))
  expect_identical(out, character(0))
})

test_that("Rscript runs a lesson's demo from another working directory", {
  rscript <- file.path(R.home("bin"), "Rscript")
  script <- file.path(DESIGN_PATTERNS_ROOT, "creational", "singleton", "singleton.R")
  old <- setwd(tempdir())
  on.exit(setwd(old), add = TRUE)
  out <- system2(rscript, shQuote(script), stdout = TRUE, stderr = TRUE)
  expect_null(attr(out, "status")) # NULL status means exit code 0
  expect_identical(out[[1]], "== Singleton ==")
  expect_true(length(out) > 3)
})
