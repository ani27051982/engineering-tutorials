# Unit tests: the runnable demo at the end of every lesson
#
# Each lesson folder has exactly one primary .R file that ends with a block
# guarded by `if (sys.nframe() == 0L) {`, so `Rscript <file>` runs a demo of
# the lesson. These tests check that every lesson has one, that sourcing a
# file (as load_all.R does) never runs it, and that every demo exits 0 and
# prints something. A new lesson without a demo fails the count test.
#
# Author: Animesh Kumar Dubey

#' Lesson folders: datastructures/<topic> and algorithms/<category>/<algorithm>,
#' without the graphutil support code.
#'
#' @return Character vector of paths relative to DSA_R_ROOT.
demo_lesson_folders <- function() {
  topics <- file.path("datastructures", list.files(file.path(DSA_R_ROOT, "datastructures")))
  categories <- setdiff(list.files(file.path(DSA_R_ROOT, "algorithms")), "graphutil")
  algorithms <- unlist(lapply(categories, function(category) {
    dir <- file.path("algorithms", category)
    file.path(dir, list.dirs(file.path(DSA_R_ROOT, dir), full.names = FALSE, recursive = FALSE))
  }))
  folders <- c(topics, algorithms)
  sort(folders[dir.exists(file.path(DSA_R_ROOT, folders))], method = "radix")
}

#' Lesson source files that contain the demo guard line.
#'
#' @return Character vector of paths relative to DSA_R_ROOT.
demo_files <- function() {
  has_guard <- function(relative) {
    any(trimws(readLines(file.path(DSA_R_ROOT, relative), warn = FALSE)) == "if (sys.nframe() == 0L) {")
  }
  files <- Filter(has_guard, dsa_r_source_files(DSA_R_ROOT))
  sort(unlist(files), method = "radix")
}

test_that("every lesson folder has exactly one demo", {
  folders <- demo_lesson_folders()
  per_folder <- table(factor(dirname(demo_files()), levels = folders))
  expect_gt(length(folders), 0L)
  missing_or_extra <- names(per_folder)[per_folder != 1L]
  expect_identical(missing_or_extra, character(0), label = paste(missing_or_extra, collapse = ", "))
  expect_equal(length(demo_files()), length(folders))
})

test_that("sourcing a lesson file does not run its demo", {
  # sys.source() is what load_all.R and dsa_r_check_unique_names() use;
  # sys.nframe() is > 0 there, so the guarded block is skipped.
  for (relative in demo_files()) {
    scratch <- new.env(parent = globalenv())
    expect_silent(sys.source(file.path(DSA_R_ROOT, relative), envir = scratch, keep.source = FALSE))
  }
})

rscript <- file.path(R.home("bin"), "Rscript")
for (relative in demo_files()) {
  test_that(paste("demo runs:", relative), {
    # Run from a temporary directory: the demo must find load_all.R by itself.
    out <- withr::with_dir(tempdir(), suppressWarnings(
      system2(rscript, shQuote(file.path(DSA_R_ROOT, relative)), stdout = TRUE, stderr = TRUE)
    ))
    status <- attr(out, "status")
    expect_true(is.null(status) || identical(status, 0L), label = paste(c(relative, tail(out, 5)), collapse = "\n"))
    expect_gt(sum(nzchar(out)), 1L)
  })
}
