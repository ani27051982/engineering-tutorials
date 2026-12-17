# Integration 4a: the tutorial Stack and Queue working together.
#
# Author: Animesh Kumar Dubey

test_that("a queue can be reversed with the tutorial stack", {
  q <- Queue$new()
  for (x in 1:10) q$enqueue(x)
  s <- Stack$new()
  while (!q$is_empty()) s$push(q$dequeue())
  while (!s$is_empty()) q$enqueue(s$pop())
  expect_equal(unlist(q$to_list()), 10:1)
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
