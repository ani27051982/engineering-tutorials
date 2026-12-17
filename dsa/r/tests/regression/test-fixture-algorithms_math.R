# Regression: dsa/fixtures/regression/algorithms/math.json
# (gcd_lcm, sieve, fast_power, mod_inverse).
#
# Author: Animesh Kumar Dubey

more_math_fixture <- read_fixture("algorithms/math.json")

test_that("math fixture has every key", {
  for (key in c("gcd_lcm", "sieve", "fast_power", "mod_inverse")) {
    expect_gt(length(more_math_fixture[[key]]), 0, label = key)
  }
})

for (case in more_math_fixture$gcd_lcm) {
  test_that(sprintf("math fixture: gcd/lcm(%s, %s)", format(case$a), format(case$b)), {
    expect_identical(gcd(case$a, case$b), as.numeric(case$gcd))
    expect_identical(lcm(case$a, case$b), as.numeric(case$lcm))
  })
}

for (case in more_math_fixture$sieve) {
  test_that(paste("math fixture: sieve n =", case$n), {
    expect_identical(sieve(case$n), normalize_value(case$expected))
  })
}

for (case in more_math_fixture$fast_power) {
  test_that(sprintf("math fixture: fast_power(%s, %s, %s)", format(case$base), format(case$exp), format(case$mod)), {
    if (identical(case$expected, "error")) {
      expect_error(fast_power(case$base, case$exp, case$mod), class = "tutorial_value_error")
    } else {
      expect_identical(fast_power(case$base, case$exp, case$mod), as.numeric(case$expected))
    }
  })
}

for (case in more_math_fixture$mod_inverse) {
  test_that(sprintf("math fixture: mod_inverse(%s, %s)", format(case$a), format(case$m)), {
    if (identical(case$expected, "error")) {
      expect_error(mod_inverse(case$a, case$m), class = "tutorial_value_error")
    } else {
      expect_identical(mod_inverse(case$a, case$m), as.numeric(case$expected))
    }
  })
}
