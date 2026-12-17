# Unit tests: Prototype (Document deep copy + registry).
#
# Author: Animesh Kumar Dubey

#' A two-section document with metadata.
make_doc <- function() {
  doc <- Document$new("Report", tags = c("draft"))
  doc$add_section(Section$new("Intro", "Hello"))
  doc$add_section(Section$new("Body", c("p1", "p2")))
  doc$metadata$author <- "ada"
  doc
}

test_that("copy() produces an equal but separate object", {
  doc <- make_doc()
  cp <- doc$copy()
  expect_false(identical(doc, cp))
  expect_equal(cp$title, "Report")
  expect_equal(cp$headings(), c("Intro", "Body"))
  expect_equal(cp$metadata$author, "ada")
})

test_that("mutating nested sections of the clone leaves the original untouched", {
  doc <- make_doc()
  cp <- doc$copy()
  cp$sections[[1]]$add_paragraph("added to the clone")
  cp$sections[[2]]$heading <- "Changed"
  expect_equal(doc$sections[[1]]$paragraphs, "Hello")
  expect_equal(doc$sections[[2]]$heading, "Body")
})

test_that("top-level fields and metadata are independent too", {
  doc <- make_doc()
  cp <- doc$copy()
  cp$title <- "Copy"
  cp$tags <- c(cp$tags, "final")
  cp$metadata$author <- "grace"
  cp$add_section(Section$new("Appendix"))
  expect_equal(doc$title, "Report")
  expect_equal(doc$tags, "draft")
  expect_equal(doc$metadata$author, "ada")
  expect_length(doc$sections, 2)
})

test_that("registry hands out independent copies", {
  reg <- PrototypeRegistry$new()
  reg$register("report", make_doc())
  a <- reg$create("report")
  b <- reg$create("report")
  a$sections[[1]]$add_paragraph("only in a")
  expect_equal(b$sections[[1]]$paragraphs, "Hello")
  expect_equal(reg$names(), "report")
})

test_that("registry keeps its own copy of the template", {
  reg <- PrototypeRegistry$new()
  template <- make_doc()
  reg$register("report", template)
  template$title <- "mutated after register"
  expect_equal(reg$create("report")$title, "Report")
})

test_that("unknown prototype and non-prototypes are errors", {
  reg <- PrototypeRegistry$new()
  expect_error(reg$create("nope"), class = "unknown_prototype_error")
  expect_error(reg$register("x", list()), "copy")
})
