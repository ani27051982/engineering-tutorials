# Integration: Flyweight + Composite. Two regions are forests sharing one
# TreeFactory, so a type used in both exists once; the map is exported as a
# file tree with one file per tree, sized by the length of its drawn line.
#
# Author: Animesh Kumar Dubey

export_region <- function(name, forest) {
  region <- Directory$new(name)
  lines <- forest$draw()
  for (i in seq_along(lines)) region$add(File$new(sprintf("tree-%d.txt", i - 1L), nchar(lines[[i]])))
  region
}

test_that("regions share tree types and export as a file tree", {
  factory <- TreeFactory$new()
  north <- Forest$new(factory)
  south <- Forest$new(factory)
  for (x in 0:2) north$plant_tree(x, 0, "Pine", "green", "needles")
  south_pine <- south$plant_tree(0, 9, "Pine", "green", "needles")
  south$plant_tree(1, 9, "Birch", "white", "papery")

  expect_equal(factory$type_count(), 2) # five trees, two shared types
  expect_true(identical(factory$types()[[1]], south_pine$type()))

  world <- Directory$new("world")
  world$add(export_region("north", north))
  world$add(export_region("south", south))
  expect_equal(world$size(), sum(nchar(c(north$draw(), south$draw()))))
  expect_equal(world$file_count(), 5)
  expect_equal(world$listing()[1:2], c("world/ (155 B)", "  north/ (93 B)"))
  found <- world$find_by_extension("txt")
  expect_equal(found[[length(found)]], "world/south/tree-1.txt")
})
