# Integration: Composite + Abstract Factory + Observer. A file tree is shown
# as widgets of one theme; a "theme.changed" event on the EventBus swaps the
# factory, so no widget of the old theme survives a switch.
#
# Author: Animesh Kumar Dubey

#' A browser over a composite tree: an "Open" button plus one checkbox per
#' text file, all made by the current factory.
FileBrowser <- R6::R6Class("FileBrowser", public = list(
  root = NULL, factory = NULL, selected = character(),
  initialize = function(root, factory) {
    self$root <- root
    self$factory <- factory
  },
  on_theme_changed = function(theme, topic) self$factory <- factory_for(theme),
  render = function() {
    open <- self$factory$create_button(sprintf("Open (%.0f files, %.0f B)", self$root$file_count(), self$root$size()))
    boxes <- vapply(self$root$find_by_extension("txt"), function(path) {
      self$factory$create_checkbox(path, path %in% self$selected)$render()
    }, character(1), USE.NAMES = FALSE)
    c(open$render(), boxes)
  }
))

build_home <- function() {
  home <- Directory$new("home")
  notes <- Directory$new("notes")
  notes$add(File$new("todo.txt", 12))
  notes$add(File$new("ideas.md", 30))
  home$add(notes)
  home$add(File$new("plan.txt", 8))
  home
}

test_that("the browser follows theme events and never mixes themes", {
  bus <- EventBus$new()
  browser <- FileBrowser$new(build_home(), factory_for("light"))
  browser$selected <- "home/plan.txt"
  bus$subscribe("browser", "theme.changed", browser$on_theme_changed)

  expect_equal(browser$render(), c(
    "[Light Button: Open (3 files, 50 B)]", "[Light Checkbox: _ home/notes/todo.txt]",
    "[Light Checkbox: x home/plan.txt]"
  ))
  bus$publish("theme.changed", "Dark")
  lines <- browser$render()
  expect_true(all(startsWith(lines, "[Dark ")))
  expect_equal(lines[[3]], "[Dark Checkbox: x home/plan.txt]")
})

test_that("an unknown theme event reaches the publisher and keeps the old theme", {
  bus <- EventBus$new()
  browser <- FileBrowser$new(build_home(), factory_for("dark"))
  bus$subscribe("browser", "theme.changed", browser$on_theme_changed)
  # The bus lets a handler error propagate to the publisher.
  expect_error(bus$publish("theme.changed", "neon"), class = "unknown_theme_error")
  expect_true(startsWith(browser$render()[[1]], "[Dark Button"))
})
