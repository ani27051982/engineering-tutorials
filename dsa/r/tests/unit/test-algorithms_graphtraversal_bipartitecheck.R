# Unit tests: algorithms/graphtraversal/bipartitecheck (is_bipartite, bipartite_coloring)
#
# Author: Animesh Kumar Dubey

test_that("even cycles are bipartite, odd cycles are not", {
  square <- list(c(0, 1), c(1, 2), c(2, 3), c(3, 0))
  expect_true(is_bipartite(4, square))
  expect_equal(bipartite_coloring(4, square), c(0, 1, 0, 1))
  triangle <- list(c(0, 1), c(1, 2), c(2, 0))
  expect_false(is_bipartite(3, triangle))
  expect_identical(bipartite_coloring(3, triangle), integer(0))
})

test_that("each component's smallest vertex gets colour 0", {
  expect_equal(bipartite_coloring(4, list(c(3, 2), c(1, 0))), c(0, 1, 0, 1))
  expect_equal(bipartite_coloring(3, list()), c(0, 0, 0))
})

test_that("a self-loop or an odd cycle in another component breaks bipartiteness", {
  expect_false(is_bipartite(2, list(c(0, 1), c(1, 1))))
  expect_false(is_bipartite(5, list(c(0, 1), c(2, 3), c(3, 4), c(4, 2))))
})

test_that("the empty graph is bipartite with an empty colouring", {
  expect_true(is_bipartite(0, list()))
  expect_identical(bipartite_coloring(0, list()), integer(0))
})

test_that("bipartite_coloring is a proper colouring on random even-cycle-free checks", {
  set.seed(17)
  for (trial in 1:20) {
    left <- sample(0:9, 5)
    right <- setdiff(0:9, left)
    edges <- lapply(1:12, function(k) c(sample(left, 1), sample(right, 1)))
    colour <- bipartite_coloring(10, edges)
    expect_length(colour, 10)
    for (e in edges) expect_false(colour[e[1] + 1] == colour[e[2] + 1])
  }
})

test_that("bipartite functions validate the graph", {
  expect_error(is_bipartite(2, list(c(0, 2))), class = "tutorial_index_error")
  expect_error(bipartite_coloring(2, list(c(0, 2))), class = "tutorial_index_error")
})
