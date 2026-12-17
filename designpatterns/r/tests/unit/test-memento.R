# Unit tests: Memento (editor snapshots with a bounded history).
#
# Author: Animesh Kumar Dubey

test_that("typing inserts at the cursor", {
  e <- Editor$new()
  e$type("held")
  e$move_to(2)
  e$type("LLO WOR")
  expect_equal(e$text(), "heLLO WORld")
  expect_equal(e$cursor(), 9)
})

test_that("move_to outside the text is an error and changes nothing", {
  e <- Editor$new()
  e$type("abc")
  expect_error(e$move_to(4), class = "invalid_position_error")
  expect_error(e$move_to(-1), class = "invalid_position_error")
  expect_error(e$move_to(1.5), class = "invalid_position_error")
  expect_equal(e$cursor(), 3)
  e$move_to(0)
  expect_equal(e$cursor(), 0)
})

test_that("backspace stops at the start and rejects negative counts", {
  e <- Editor$new()
  e$type("hello")
  e$move_to(3)
  e$backspace(2)
  expect_equal(c(e$text(), e$cursor()), c("hlo", "1"))
  e$backspace(50)
  expect_equal(e$text(), "lo")
  expect_equal(e$cursor(), 0)
  expect_error(e$backspace(-1), class = "invalid_count_error")
  expect_equal(e$text(), "lo")
})

test_that("positions count characters, not bytes", {
  e <- Editor$new()
  e$type("caf\u00e9")
  expect_equal(e$cursor(), 4)
  e$backspace(1)
  expect_equal(e$text(), "caf")
})

test_that("restore brings back text and cursor, more than once", {
  e <- Editor$new()
  e$type("draft")
  e$move_to(2)
  snap <- e$save()
  e$type("XYZ")
  e$move_to(0)
  e$restore(snap)
  expect_equal(e$text(), "draft")
  expect_equal(e$cursor(), 2)
  e$backspace(2)
  e$restore(snap)
  expect_equal(e$text(), "draft")
})

test_that("a snapshot from another editor is rejected", {
  a <- Editor$new()
  b <- Editor$new()
  b$type("other")
  a$type("mine")
  expect_error(a$restore(b$save()), class = "foreign_snapshot_error")
  expect_error(a$restore(list(text = "forged", cursor = 0)), class = "foreign_snapshot_error")
  expect_equal(a$text(), "mine")
})

test_that("the caretaker cannot read or change a snapshot", {
  e <- Editor$new()
  e$type("secret")
  snap <- e$save()
  expect_null(snap$open(new.env()))             # a wrong key opens nothing
  expect_null(snap$text)                        # no public field holds the text
  expect_error(snap$text <- "changed")          # R6 objects are locked
  expect_output(print(snap), "<Snapshot>")
  forged <- Snapshot$new(new.env(), "evil", 0)  # anyone can make one...
  expect_error(e$restore(forged), class = "foreign_snapshot_error") # ...but not with this editor's key
})

test_that("history is LIFO, bounded, and drops the oldest", {
  expect_error(History$new(0), class = "invalid_max_size_error")
  expect_error(History$new(1.5), class = "invalid_max_size_error")
  h <- History$new(2)
  expect_true(h$is_empty())
  h$push("a")
  h$push("b")
  h$push("c")
  expect_equal(h$size(), 2)
  expect_equal(h$pop(), "c")
  expect_equal(h$pop(), "b")
  expect_error(h$pop(), class = "empty_history_error")
  expect_true(h$is_empty())
})
