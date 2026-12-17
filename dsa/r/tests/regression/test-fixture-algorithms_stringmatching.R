# Regression: dsa/fixtures/regression/algorithms/stringmatching.json
# (search, prefix_function, rabin_karp_hash, z_array, manacher).
# Every `search` case runs against all four search functions.
#
# Author: Animesh Kumar Dubey

more_sm_fixture <- read_fixture("algorithms/stringmatching.json")
more_sm_searches <- list(naive_search = naive_search, kmp_search = kmp_search,
                         rabin_karp_search = rabin_karp_search, z_search = z_search)

test_that("stringmatching fixture has every key", {
  for (key in c("search", "prefix_function", "rabin_karp_hash", "z_array", "manacher")) {
    expect_gt(length(more_sm_fixture[[key]]), 0, label = key)
  }
})

for (case in more_sm_fixture$search) {
  test_that(paste("stringmatching fixture: search:", case$name), {
    for (fn_name in names(more_sm_searches)) {
      fn <- more_sm_searches[[fn_name]]
      if (identical(case$expected, "error")) {
        expect_error(fn(case$text, case$pattern), class = "tutorial_value_error", label = fn_name)
      } else {
        expect_identical(fn(case$text, case$pattern), normalize_value(case$expected), label = fn_name)
      }
    }
  })
}

for (case in more_sm_fixture$prefix_function) {
  test_that(sprintf("stringmatching fixture: prefix_function('%s')", case$pattern), {
    expect_identical(prefix_function(case$pattern), normalize_value(case$expected))
  })
}

for (case in more_sm_fixture$rabin_karp_hash) {
  test_that(sprintf("stringmatching fixture: rabin_karp_hash('%s')", case$text), {
    expect_identical(rabin_karp_hash(case$text), as.numeric(case$expected))
  })
}

for (case in more_sm_fixture$z_array) {
  test_that(sprintf("stringmatching fixture: z_array('%s')", case$text), {
    expect_identical(z_array(case$text), normalize_value(case$expected))
  })
}

for (case in more_sm_fixture$manacher) {
  test_that(sprintf("stringmatching fixture: manacher('%s')", case$text), {
    expect_identical(manacher(case$text), case$expected)
  })
}
