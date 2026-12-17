# Unit tests: algorithms/greedy/huffmancoding (huffman_codes, huffman_total_bits)
#
# Author: Animesh Kumar Dubey

test_that("huffman_codes reproduces the CLRS example in input order", {
  freqs <- list(list("a", 45), list("b", 13), list("c", 12), list("d", 16), list("e", 9), list("f", 5))
  expect_identical(huffman_codes(freqs),
                   c(a = "0", b = "101", c = "100", d = "111", e = "1101", f = "1100"))
  expect_identical(huffman_total_bits(freqs), 224)
})

test_that("huffman_codes uses (frequency, creation number) to break ties", {
  expect_identical(huffman_codes(c(a = 1, b = 1, c = 2)), c(a = "10", b = "11", c = "0"))
  expect_identical(huffman_codes(c(c = 2, b = 1, a = 1)), c(c = "0", b = "10", a = "11"))
})

test_that("huffman_codes gives a single symbol the code '0'", {
  expect_identical(huffman_codes(c(x = 7)), c(x = "0"))
  expect_identical(huffman_total_bits(c(x = 7)), 7)
})

test_that("huffman codes are prefix-free", {
  set.seed(5)
  for (trial in 1:20) {
    n <- sample(2:12, 1)
    codes <- huffman_codes(stats::setNames(sample(1:20, n, replace = TRUE), letters[1:n]))
    for (i in seq_along(codes)) for (j in seq_along(codes)) {
      if (i != j) expect_false(startsWith(codes[[j]], codes[[i]]))
    }
  }
})

test_that("huffman_codes rejects empty input, non-positive frequencies and duplicates", {
  expect_error(huffman_codes(list()), class = "tutorial_value_error")
  expect_error(huffman_codes(c(a = 0, b = 1)), class = "tutorial_value_error")
  expect_error(huffman_codes(list(list("a", 1), list("a", 2))), class = "tutorial_value_error")
  expect_error(huffman_codes(list(list("a"))), class = "tutorial_value_error")
  expect_error(huffman_total_bits(list()), class = "tutorial_value_error")
})
