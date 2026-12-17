# Integration (DS): both hash tables agree with R's built-in hash map (an
# environment created with new.env(hash = TRUE)) on seeded random
# put/get/remove/contains operations, and with each other on capacity.
#
# Author: Animesh Kumar Dubey

test_that("chaining and probing tables agree with an environment used as a map", {
  set.seed(501)
  chaining <- ChainingHashTable$new()
  probing <- LinearProbingHashTable$new()
  builtin <- new.env(hash = TRUE, parent = emptyenv())
  key_name <- function(k) format(k, scientific = FALSE)   # environment keys are strings
  for (step in 1:2000) {
    k <- sample(-40:120, 1)
    op <- sample(c("put", "put", "remove", "get"), 1)
    if (op == "put") {
      v <- sample(1000, 1)
      is_new <- !exists(key_name(k), envir = builtin, inherits = FALSE)
      expect_equal(chaining$put(k, v), is_new)
      expect_equal(probing$put(k, v), is_new)
      assign(key_name(k), v, envir = builtin)
    } else if (op == "remove") {
      present <- exists(key_name(k), envir = builtin, inherits = FALSE)
      expect_equal(chaining$remove(k), present)
      expect_equal(probing$remove(k), present)
      if (present) rm(list = key_name(k), envir = builtin)
    } else {
      present <- exists(key_name(k), envir = builtin, inherits = FALSE)
      expect_equal(chaining$contains(k), present)
      expect_equal(probing$contains(k), present)
      if (present) {
        expect_equal(chaining$get(k), get(key_name(k), envir = builtin))
        expect_equal(probing$get(k), get(key_name(k), envir = builtin))
      }
    }
    if (step %% 250 == 0) {
      keys <- sort(as.numeric(ls(builtin)))
      expect_equal(chaining$keys(), keys)
      expect_equal(probing$keys(), keys)
      expect_equal(chaining$size(), length(keys))
      expect_equal(chaining$capacity(), probing$capacity())
    }
  }
})
