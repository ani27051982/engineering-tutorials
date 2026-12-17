# Integration: the sliding-window lessons and three_sum against brute force
# on seeded random inputs.
#
# Author: Animesh Kumar Dubey

test_that("max_sum_subarray equals the best of all k-windows", {
  set.seed(301)
  for (trial in 1:50) {
    xs <- sample(-20:20, sample(1:30, 1), replace = TRUE)
    k <- sample(seq_along(xs), 1)
    brute <- max(vapply(seq_len(length(xs) - k + 1), function(i) sum(xs[i:(i + k - 1)]), numeric(1)))
    expect_identical(max_sum_subarray(xs, k), as.numeric(brute))
  }
})

test_that("longest_substring_without_repeats equals the leftmost longest distinct substring", {
  set.seed(302)
  for (trial in 1:50) {
    s <- paste(sample(c("a", "b", "c", "d"), sample(0:15, 1), replace = TRUE), collapse = "")
    n <- nchar(s)
    best <- ""
    for (i in seq_len(n)) for (j in i:n) {
      sub <- substr(s, i, j)
      if (!anyDuplicated(strsplit(sub, "")[[1]]) && nchar(sub) > nchar(best)) best <- sub
    }
    expect_identical(longest_substring_without_repeats(s), best, label = s)
  }
})

test_that("minimum_window_substring equals the leftmost shortest covering window", {
  covers <- function(sub, t) {
    tab_t <- table(strsplit(t, "")[[1]])
    tab_s <- table(factor(strsplit(sub, "")[[1]], levels = names(tab_t)))
    all(tab_s >= tab_t)
  }
  set.seed(303)
  for (trial in 1:40) {
    s <- paste(sample(c("a", "b", "c"), sample(0:12, 1), replace = TRUE), collapse = "")
    t <- paste(sample(c("a", "b", "c"), sample(1:3, 1), replace = TRUE), collapse = "")
    n <- nchar(s)
    best <- ""
    for (len in seq_len(n)) {
      for (i in seq_len(n - len + 1)) {
        if (covers(substr(s, i, i + len - 1), t)) { best <- substr(s, i, i + len - 1); break }
      }
      if (nzchar(best)) break
    }
    expect_identical(minimum_window_substring(s, t), best, label = paste(s, t))
  }
})

test_that("three_sum equals the distinct sorted triplets found by brute force", {
  set.seed(304)
  for (trial in 1:30) {
    xs <- sample(-6:6, sample(0:12, 1), replace = TRUE)
    target <- sample(-3:3, 1)
    found <- list()
    n <- length(xs)
    if (n >= 3) for (i in 1:(n - 2)) for (j in (i + 1):(n - 1)) for (k in (j + 1):n) {
      if (xs[i] + xs[j] + xs[k] == target) found[[length(found) + 1]] <- sort(as.numeric(xs[c(i, j, k)]))
    }
    found <- unique(found)
    if (length(found) > 0) {
      keys <- do.call(rbind, found)
      found <- found[do.call(order, as.data.frame(keys))]
    }
    expect_identical(three_sum(xs, target), found)
  }
})
