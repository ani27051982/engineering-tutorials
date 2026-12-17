# Integration: the four string-search lessons (naive, KMP, Rabin-Karp, Z)
# agree on seeded random texts and patterns, and KMP's prefix function and
# the Z-array describe the same borders.
#
# Author: Animesh Kumar Dubey

more_int_random_string <- function(alphabet, n) paste(sample(alphabet, n, replace = TRUE), collapse = "")

test_that("naive, KMP, Rabin-Karp and Z search report the same positions", {
  set.seed(2024)
  for (trial in 1:150) {
    alphabet <- if (trial %% 2 == 0) c("a", "b") else c("a", "b", "c", "$", "#")
    text <- more_int_random_string(alphabet, sample(0:40, 1))
    pattern <- more_int_random_string(alphabet, sample(1:5, 1))
    expected <- naive_search(text, pattern)
    label <- sprintf("text '%s', pattern '%s'", text, pattern)
    expect_identical(kmp_search(text, pattern), expected, label = paste("kmp", label))
    expect_identical(rabin_karp_search(text, pattern), expected, label = paste("rabin-karp", label))
    expect_identical(z_search(text, pattern), expected, label = paste("z", label))
  }
})

test_that("the longest border from prefix_function matches the Z-array", {
  set.seed(7)
  for (trial in 1:60) {
    s <- more_int_random_string(c("a", "b"), sample(1:25, 1))
    n <- nchar(s)
    z <- z_array(s)
    # A border of length L exists when the suffix starting at n - L matches the prefix.
    from_z <- max(c(0, vapply(seq_len(n - 1), function(i) if (z[i + 1] == n - i) n - i else 0, numeric(1))))
    expect_identical(tail(prefix_function(s), 1), from_z, label = s)
  }
})
