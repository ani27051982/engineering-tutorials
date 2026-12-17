# Named regressions for Abstract Factory, Bridge, Composite and Flyweight.
# Each test name says which bug it guards against.
#
# Author: Animesh Kumar Dubey

test_that("bug: factory_for fell back to a default theme, so a typo got the light theme", {
  expect_error(factory_for("drak"), class = "unknown_theme_error")
})

test_that("bug: the dialog built one widget with LightButton$new(), mixing themes in dark mode", {
  for (theme in themes()) {
    lines <- LoginDialog$new(factory_for(theme))$render()
    expect_true(all(startsWith(lines, paste0("[", theme_title(theme), " "))), info = theme)
  }
})

test_that("bug: a remote that added the step itself pushed the volume past 100", {
  r <- BasicRemote$new(Radio$new())
  r$toggle_power()
  for (i in 1:15) {
    r$volume_up()
    expect_true(r$device()$volume() <= 100)
  }
})

test_that("bug: channel down from 1 reached channel 0 instead of the last channel", {
  for (d in list(Tv$new(), Radio$new())) {
    r <- BasicRemote$new(d)
    r$toggle_power()
    r$channel_down()
    expect_equal(d$channel(), d$channel_count())
  }
})

test_that("bug: checking only identical(child, self) let c$add(a) close a cycle", {
  a <- Directory$new("a")
  b <- Directory$new("b")
  c <- Directory$new("c")
  a$add(b)
  b$add(c)
  expect_error(c$add(a), class = "tree_error")
  expect_equal(a$size(), 0)
})

test_that("bug: paste0('dir/', character()) returned 'dir/' as a match for an empty subtree", {
  d <- Directory$new("d")
  d$add(Directory$new("empty"))
  expect_equal(d$find_by_extension("txt"), character())
  expect_equal(Directory$new("e")$listing(), "e/ (0 B)")
})

test_that("bug: grepl('.txt', name) matched notes.txt.bak and the dotfile .txt", {
  d <- Directory$new("d")
  for (n in c("notes.txt.bak", ".txt", "a.txt", "atxt")) d$add(File$new(n, 1))
  expect_equal(d$find_by_extension("txt"), "d/a.txt")
})

test_that("bug: sort() used the locale and listed 'app.bin' before 'Build'", {
  d <- Directory$new("p")
  for (n in c("src", "app.bin", "README", "Build")) d$add(File$new(n, 0))
  expect_equal(d$listing(), c("p/ (0 B)", "  Build (0 B)", "  README (0 B)", "  app.bin (0 B)", "  src (0 B)"))
})

test_that("bug: a cache key of paste0(name, color, texture) merged ('ab','c','d') and ('a','bc','d')", {
  f <- TreeFactory$new()
  f$get_tree_type("ab", "c", "d")
  f$get_tree_type("a", "bc", "d")
  expect_equal(f$type_count(), 2)
})

test_that("bug: caching the type before validating left a blank type behind", {
  forest <- Forest$new()
  expect_error(forest$plant_tree(0, 0, "Oak", "green", " "), class = "blank_field_error")
  expect_equal(forest$type_count(), 0)
  expect_equal(forest$memory_estimate()$with_flyweight, 0)
})
