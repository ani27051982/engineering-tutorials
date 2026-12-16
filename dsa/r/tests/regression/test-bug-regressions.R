# Regression: named tests for bugs that are easy to reintroduce.
# Each test name says which bug it guards against.

test_that("quick_sort on 10,000 sorted elements neither recurses deeply nor goes quadratic", {
  # Bug: first-element pivot on sorted input -> n-deep recursion
  # ("evaluation nested too deeply" in R) and O(n^2) time.
  xs <- as.numeric(1:10000)
  expect_equal(quick_sort(xs), xs)
  expect_equal(quick_sort(rev(xs)), xs)
})

test_that("quick_sort on 10,000 equal elements stays fast (three-way partition)", {
  # Bug: two-way partition puts every equal element on one side -> O(n^2).
  elapsed <- system.time(result <- quick_sort(rep(7, 10000)))[["elapsed"]]
  expect_equal(result, rep(7, 10000))
  expect_lt(elapsed, 10)
})

test_that("queue wrap-then-grow keeps FIFO order", {
  # Bug: growing by copying the raw buffer leaves the wrapped tail in front.
  q <- Queue$new()
  for (x in 1:4) q$enqueue(x)
  q$dequeue(); q$dequeue(); q$dequeue()
  for (x in 5:7) q$enqueue(x)     # buffer is now full and wrapped: 5 6 7 4
  q$enqueue(8)                    # forces the grow
  out <- c()
  while (!q$is_empty()) out <- c(out, q$dequeue())
  expect_equal(out, 4:8)
})

test_that("BST remove of the root with two children uses the in-order successor", {
  # Bug: replacing the root with its predecessor, or losing the successor's right subtree.
  t <- BinarySearchTree$new()
  for (x in c(50, 30, 70, 60, 80, 65)) t$insert(x)
  expect_true(t$remove(50))
  expect_equal(t$preorder(), c(60, 30, 70, 65, 80))
  expect_equal(t$inorder(), c(30, 60, 65, 70, 80))
  expect_equal(t$size(), 5)
})

test_that("BST built from 3,000 sorted keys does not overflow R's C stack", {
  # Bug: a recursive height()/inorder() on a degenerate (chain-shaped) tree
  # fails after about a thousand nested calls in R. Ours are iterative.
  # (3,000 rather than 10,000 keys: sorted inserts into an unbalanced tree
  # are O(n^2) by design, and 3,000 is already far past the limit.)
  t <- BinarySearchTree$new()
  for (x in 1:3000) t$insert(x)
  expect_equal(t$height(), 3000)
  expect_equal(t$inorder(), as.numeric(1:3000))
  expect_equal(t$preorder(), as.numeric(1:3000))
  expect_true(t$remove(1))
  expect_equal(t$min(), 2)
})

test_that("DFS on a 10,000-vertex path does not hit R's recursion limit", {
  # Bug: textbook recursive DFS nests one call per vertex on a path graph.
  n <- 10000
  g <- Graph$new(n, directed = TRUE)
  for (u in 0:(n - 2)) g$add_edge(u, u + 1)
  expect_equal(g$dfs(0), 0:(n - 1))
})

test_that("linked list pop_back to empty then push_back keeps the tail consistent", {
  # Bug: tail still points at the removed node, so the next push_back is lost.
  lst <- LinkedList$new()
  lst$push_back(1); lst$push_back(2)
  lst$pop_back(); lst$pop_back()
  lst$push_back(3)
  expect_equal(lst$to_list(), list(3))
  expect_equal(lst$pop_front(), 3)
  expect_equal(lst$size(), 0)
})

test_that("dynamic array stores NULL without deleting a slot", {
  # Bug (R-specific): `x[[i]] <- NULL` removes element i from a list.
  arr <- DynamicArray$new()
  arr$push(1); arr$push(2)
  arr$set(0, NULL)
  expect_equal(arr$size(), 2)
  expect_null(arr$get(0))
  expect_equal(arr$get(1), 2)
})

test_that("binary_search returns the leftmost of many duplicates", {
  # Bug: classic binary search returns whichever duplicate the midpoint hits.
  xs <- c(rep(1, 5), rep(2, 1000), 3)
  expect_equal(binary_search(xs, 2), 5)
})

test_that("fibonacci(70) is exact, not rounded", {
  # Bug (R-specific): R integers overflow at 2^31 - 1 and become NA; doubles are
  # exact only up to 2^53, which fib(70) is below.
  expect_identical(fibonacci(70), 190392490709135)
  expect_identical(sprintf("%.0f", fibonacci_memo(70)), "190392490709135")
})
