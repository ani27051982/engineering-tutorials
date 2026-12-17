# Integration: the math lessons agree with each other. For every prime p from
# the sieve, Fermat's little theorem gives the modular inverse as
# a^(p-2) mod p, which must equal the extended-Euclid answer; gcd and lcm
# multiply back to |a * b|.
#
# Author: Animesh Kumar Dubey

test_that("mod_inverse(a, p) equals fast_power(a, p - 2, p) for sieve primes", {
  set.seed(9)
  for (p in sieve(200)) {
    for (a in unique(sample(1:(5 * p), 5))) {
      if (a %% p == 0) {
        expect_error(mod_inverse(a, p), class = "tutorial_value_error")
      } else {
        expect_identical(mod_inverse(a, p), fast_power(a, p - 2, p), label = sprintf("a=%d p=%d", a, p))
      }
    }
  }
})

test_that("mod_inverse exists exactly when gcd(a, m) == 1", {
  for (m in 2:30) for (a in 0:(m - 1)) {
    if (gcd(a, m) == 1) {
      expect_identical((a * mod_inverse(a, m)) %% m, 1 %% m)
    } else {
      expect_error(mod_inverse(a, m), class = "tutorial_value_error")
    }
  }
})

test_that("gcd(a, b) * lcm(a, b) == |a * b|", {
  set.seed(10)
  for (trial in 1:100) {
    a <- as.numeric(sample(-10000:10000, 1)); b <- as.numeric(sample(-10000:10000, 1))
    expect_identical(gcd(a, b) * lcm(a, b), abs(a * b))
  }
})

test_that("a prime from the sieve has gcd 1 with every smaller positive number", {
  for (p in sieve(60)) expect_true(all(vapply(seq_len(p - 1), function(k) gcd(k, p), numeric(1)) == 1))
})
