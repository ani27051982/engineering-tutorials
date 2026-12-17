# Unit tests: datastructures/hashtable (ChainingHashTable, LinearProbingHashTable)
#
# Both tables promise the same behaviour, so the shared tests run against
# both classes; the tests after them are specific to one representation.
#
# Author: Animesh Kumar Dubey

for (cls in list(ChainingHashTable, LinearProbingHashTable)) {
  local({
    Table <- cls
    name <- Table$classname

    test_that(paste(name, "starts empty with capacity 8"), {
      t <- Table$new()
      expect_true(t$is_empty())
      expect_equal(t$size(), 0)
      expect_equal(t$capacity(), 8)
      expect_equal(t$keys(), numeric(0))
      expect_equal(t$items(), list())
    })

    test_that(paste(name, "puts, updates, gets and removes"), {
      t <- Table$new()
      expect_true(t$put(5, 50))
      expect_true(t$put(13, 130))                 # collides with 5 at capacity 8
      expect_false(t$put(5, 55))                  # update
      expect_equal(t$size(), 2)
      expect_equal(t$get(5), 55)
      expect_equal(t$get(13), 130)
      expect_true(t$contains(13))
      expect_false(t$contains(21))
      expect_true(t$remove(5))
      expect_false(t$remove(5))
      expect_false(t$contains(5))
      expect_equal(t$get(13), 130)
      expect_equal(t$size(), 1)
    })

    test_that(paste(name, "signals tutorial_key_error for a missing key"), {
      t <- Table$new()
      expect_error(t$get(1), class = "tutorial_key_error")
      expect_error(t$get(1), class = "tutorial_error")
      t$put(1, 10)
      t$remove(1)
      expect_error(t$get(1), class = "tutorial_key_error")
    })

    test_that(paste(name, "rejects keys that are not single whole numbers"), {
      t <- Table$new()
      expect_error(t$put(1.5, 1), class = "tutorial_value_error")
      expect_error(t$put("a", 1), class = "tutorial_value_error")
      expect_error(t$get(c(1, 2)), class = "tutorial_value_error")
      expect_error(t$contains(NA), class = "tutorial_value_error")
    })

    test_that(paste(name, "handles negative keys with floored modulo"), {
      t <- Table$new()
      for (k in c(-1, 7, -9, 15)) t$put(k, k)      # all in bucket 7
      expect_equal(t$keys(), c(-9, -1, 7, 15))
      expect_equal(t$get(-9), -9)
      expect_true(t$remove(-1))
      expect_equal(t$get(15), 15)
    })

    test_that(paste(name, "doubles when the load factor would pass 3/4"), {
      t <- Table$new()
      for (k in 1:6) t$put(k, k)                  # 6 / 8 = 3/4: still fits
      expect_equal(t$capacity(), 8)
      t$put(7, 7)
      expect_equal(t$capacity(), 16)
      for (k in 8:12) t$put(k, k)                 # 12 / 16
      expect_equal(t$capacity(), 16)
      t$put(13, 13)
      expect_equal(t$capacity(), 32)
      expect_equal(t$keys(), as.numeric(1:13))
      for (k in 1:13) expect_equal(t$get(k), k)
    })

    test_that(paste(name, "keys and items come out sorted by key"), {
      t <- Table$new()
      for (k in c(30, -2, 17, 4)) t$put(k, k * 10)
      expect_equal(t$keys(), c(-2, 4, 17, 30))
      expect_equal(t$items(), list(list(-2, -20), list(4, 40), list(17, 170), list(30, 300)))
    })

    test_that(paste(name, "stores values of any type, NULL included"), {
      t <- Table$new()
      t$put(1, "one"); t$put(2, NULL); t$put(3, list(a = 1))
      expect_equal(t$get(1), "one")
      expect_null(t$get(2))
      expect_true(t$contains(2))
      expect_equal(t$get(3), list(a = 1))
    })
  })
}

test_that("linear probing reuses a tombstone for a new key", {
  t <- LinearProbingHashTable$new()
  for (k in c(1, 9, 17)) t$put(k, k)
  t$remove(9)
  expect_true(t$put(25, 25))           # bucket 1: walks 1, (tombstone), 17, EMPTY -> reuses the tombstone
  expect_equal(t$capacity(), 8)
  for (k in c(1, 17, 25)) expect_equal(t$get(k), k)
})

test_that("linear probing rebuilds at the same capacity when tombstones fill the table", {
  t <- LinearProbingHashTable$new()
  for (round in 1:20) {
    t$put(round, round)
    t$remove(round)                    # leaves one tombstone per round
    expect_equal(t$capacity(), 8)      # never more than one live key: no doubling
  }
  expect_true(t$is_empty())
  expect_false(t$contains(99))         # the probe still terminates
})

test_that("chaining keeps every colliding key reachable", {
  t <- ChainingHashTable$new()
  keys <- c(1, 9, 17, -7, 25, 33)      # all bucket 1 at capacity 8 ... until it grows
  for (k in keys) t$put(k, -k)
  for (k in keys) expect_equal(t$get(k), -k)
  t$remove(17)
  expect_equal(t$keys(), sort(setdiff(keys, 17)))
})
