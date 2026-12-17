# Unit tests: Composite (files and directories).
#
# Author: Animesh Kumar Dubey

test_that("sizes and counts roll up", {
  root <- Directory$new("root")
  docs <- Directory$new("docs")
  empty <- Directory$new("empty")
  docs$add(File$new("a.txt", 40))
  docs$add(File$new("b.md", 60))
  root$add(docs)
  root$add(File$new("c.txt", 5))
  root$add(empty)
  expect_equal(c(root$size(), docs$size(), empty$size()), c(105, 100, 0))
  expect_equal(c(root$file_count(), empty$file_count()), c(3, 0))
})

test_that("a file and a directory share the Node interface", {
  nodes <- list(File$new("a.txt", 3), Directory$new("d"))
  for (n in nodes) expect_s3_class(n, "Node")
  expect_false(nodes[[1]]$is_directory())
  expect_true(nodes[[2]]$is_directory())
  expect_equal(nodes[[1]]$listing(), "a.txt (3 B)")
  expect_equal(nodes[[2]]$listing(), "d/ (0 B)")
})

test_that("the listing is sorted in code point order and indented", {
  project <- Directory$new("project")
  src <- Directory$new("src")
  build <- Directory$new("Build")
  src$add(File$new("util.go", 30))
  src$add(File$new("main.go", 120))
  build$add(File$new("app.bin", 2048))
  project$add(src)
  project$add(File$new("README", 7))
  project$add(build)
  expect_equal(project$listing(), c(
    "project/ (2205 B)", "  Build/ (2048 B)", "    app.bin (2048 B)", "  README (7 B)",
    "  src/ (150 B)", "    main.go (120 B)", "    util.go (30 B)"
  ))
  expect_equal(vapply(project$children(), function(k) k$name(), character(1)), c("Build", "README", "src"))
})

test_that("find_by_extension uses the text after the last dot", {
  home <- Directory$new("home")
  notes <- Directory$new("notes")
  notes$add(File$new("todo.txt", 1))
  notes$add(File$new("notes.txt.bak", 2))
  home$add(notes)
  for (n in c("archive.tar.gz", ".txt", "Makefile")) home$add(File$new(n, 1))
  expect_equal(home$find_by_extension("txt"), "home/notes/todo.txt")
  expect_equal(home$find_by_extension("gz"), "home/archive.tar.gz")
  expect_equal(home$find_by_extension("tar"), character())
  expect_equal(home$find_by_extension("TXT"), character())
  expect_equal(File$new("plan.txt", 1)$find_by_extension("txt"), "plan.txt")
})

test_that("invalid names and sizes are errors", {
  for (name in c("", "   ", "a/b")) {
    expect_error(File$new(name, 1), class = "invalid_node_error")
    expect_error(Directory$new(name), class = "invalid_node_error")
  }
  expect_error(File$new("x", -1), class = "invalid_node_error")
  expect_error(File$new("x", 1.5), class = "invalid_node_error")
  expect_equal(File$new("zero", 0)$size(), 0)
})

test_that("adding to a file is an error", {
  expect_error(File$new("a.txt", 1)$add(File$new("b.txt", 2)), class = "not_a_directory_error")
})

test_that("a directory cannot contain itself", {
  a <- Directory$new("a")
  b <- Directory$new("b")
  c <- Directory$new("c")
  expect_error(a$add(a), class = "tree_error")
  a$add(b)
  b$add(c)
  expect_error(c$add(a), class = "tree_error")
  expect_true(a$contains(c))
  expect_false(c$contains(a))
  expect_true(c$has_parent())
  expect_false(a$has_parent())
})

test_that("one parent per node and unique names per directory", {
  x <- Directory$new("x")
  y <- Directory$new("y")
  f <- File$new("f.txt", 10)
  x$add(f)
  expect_error(y$add(f), class = "tree_error")
  expect_error(x$add(File$new("f.txt", 99)), class = "tree_error")
  expect_equal(c(x$size(), y$size()), c(10, 0))
})

test_that("contains() is identity, not an equal name", {
  d <- Directory$new("d")
  d$add(File$new("same", 1))
  expect_false(d$contains(File$new("same", 1)))
})

test_that("sizes beyond 32-bit integers stay exact", {
  d <- Directory$new("big")
  d$add(File$new("a", 3e9))
  d$add(File$new("b", 3e9))
  expect_equal(d$listing()[[1]], "big/ (6000000000 B)")
})
