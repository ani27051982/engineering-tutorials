# Integration 4: containers working together.

test_that("a queue can be reversed with the tutorial stack", {
  q <- Queue$new()
  for (x in 1:10) q$enqueue(x)
  s <- Stack$new()
  while (!q$is_empty()) s$push(q$dequeue())
  while (!s$is_empty()) q$enqueue(s$pop())
  expect_equal(unlist(q$to_list()), 10:1)
})

test_that("linked list -> dynamic array -> merge_sort round trip", {
  set.seed(21)
  xs <- sample(-50:50, 23, replace = TRUE)
  lst <- LinkedList$new()
  for (x in xs) lst$push_back(x)

  arr <- DynamicArray$new()
  for (value in lst$to_list()) arr$push(value)
  expect_equal(arr$size(), lst$size())
  expect_equal(arr$capacity(), 32)  # 4 -> 8 -> 16 -> 32 for 23 elements

  sorted <- merge_sort(arr$to_list())
  expect_equal(sorted, as.numeric(sort(xs)))

  # And back again: rebuild a linked list from the sorted values.
  back <- LinkedList$new()
  for (x in sorted) back$push_back(x)
  expect_equal(unlist(back$to_list()), sorted)
  back$reverse()
  expect_equal(unlist(back$to_list()), rev(sorted))
})

test_that("balanced brackets with the stack, processed in arrival order with the queue", {
  is_balanced <- function(text) {
    pairs <- c(")" = "(", "]" = "[", "}" = "{")
    s <- Stack$new()
    pending <- Queue$new()
    for (ch in strsplit(text, "")[[1]]) pending$enqueue(ch)
    while (!pending$is_empty()) {
      ch <- pending$dequeue()
      if (ch %in% pairs) s$push(ch)
      if (ch %in% names(pairs)) {
        if (s$is_empty() || s$pop() != pairs[[ch]]) return(FALSE)
      }
    }
    s$is_empty()
  }
  expect_true(is_balanced("{[()()]}"))
  expect_false(is_balanced("([)]"))
  expect_false(is_balanced("(("))
})
