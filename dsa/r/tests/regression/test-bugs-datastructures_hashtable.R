# Regression: named bugs in the hash tables (contract section 4).
#
# Author: Animesh Kumar Dubey

test_that("probing_remove_leaves_tombstone_not_empty", {
  # Bug: remove() empties the slot, cutting the probe chain 1 -> 9 -> 17.
  t <- LinearProbingHashTable$new()
  for (k in c(1, 9, 17)) t$put(k, k * 10)
  t$remove(9)
  expect_equal(t$get(17), 170)
  expect_true(t$contains(17))
})

test_that("probing_tombstones_count_toward_load_factor", {
  # Bug: only live keys count toward the load factor, so put/remove churn
  # fills every slot with tombstones and a miss probes forever.
  t <- LinearProbingHashTable$new()
  for (k in 0:199) {
    t$put(k, k)
    if (k >= 3) t$remove(k - 3)
  }
  expect_equal(t$size(), 3)
  expect_false(t$contains(1000))   # terminates: an EMPTY slot always exists
  expect_equal(t$keys(), c(197, 198, 199))
})

test_that("hash_negative_keys_use_floored_modulo", {
  expect_equal(ds_hash_bucket(-1, 8), 7)
  expect_equal(ds_hash_bucket(-9, 8), 7)
  for (Table in list(ChainingHashTable, LinearProbingHashTable)) {
    t <- Table$new()
    t$put(-1, "minus one"); t$put(7, "seven")   # same bucket
    expect_equal(t$get(-1), "minus one")
    expect_equal(t$get(7), "seven")
  }
})

test_that("hash_update_does_not_grow_or_double_count", {
  for (Table in list(ChainingHashTable, LinearProbingHashTable)) {
    t <- Table$new()
    for (k in 1:6) t$put(k, k)
    for (round in 1:10) expect_false(t$put(3, round))
    expect_equal(t$size(), 6)
    expect_equal(t$capacity(), 8)
    expect_equal(t$get(3), 10)
  }
})
