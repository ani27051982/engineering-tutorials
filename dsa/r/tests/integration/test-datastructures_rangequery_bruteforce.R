# Integration (DS): segment tree and Fenwick tree agree with each other and
# with brute force (sum()/min() over a plain vector) on seeded random
# updates and queries.
#
# Author: Animesh Kumar Dubey

test_that("segment tree, Fenwick tree and brute force agree on random updates", {
  set.seed(401)
  for (n in c(1, 5, 7, 11, 32, 50)) {
    xs <- sample(-50:50, n, replace = TRUE)
    st <- SegmentTree$new(xs)
    ft <- FenwickTree$new(xs)
    plain <- as.numeric(xs)
    for (step in 1:150) {
      # sample.int, not sample(a:b, 1): sample(4, 1) means sample(1:4, 1) in R.
      i <- sample.int(n, 1) - 1
      if (runif(1) < 0.4) {
        value <- sample(-50:50, 1)
        st$update(i, value)
        if (runif(1) < 0.5) ft$update(i, value) else ft$add(i, value - ft$get(i))
        plain[i + 1] <- value
      } else {
        l <- sample.int(n, 1) - 1
        r <- l + sample.int(n - l, 1) - 1
        expected_sum <- sum(plain[(l + 1):(r + 1)])
        expect_equal(st$range_sum(l, r), expected_sum)
        expect_equal(ft$range_sum(l, r), expected_sum)
        expect_equal(st$range_min(l, r), min(plain[(l + 1):(r + 1)]))
        expect_equal(ft$prefix_sum(r), sum(plain[1:(r + 1)]))
      }
    }
    expect_equal(st$to_list(), plain)
    expect_equal(ft$to_list(), plain)
  }
})
