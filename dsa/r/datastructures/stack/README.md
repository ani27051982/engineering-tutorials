# Stack (R)

File: [`stack.R`](stack.R) · class `Stack` (R6)

## Concept
Last in, first out (LIFO): the most recently pushed value is the first one
popped, like a pile of plates. Backed by an R list that doubles when full;
`count` marks the top.

## When to use
* Undo history, matching brackets, evaluating expressions.
* Turning recursion into a loop: this repo's BST traversals and graph DFS use
  this `Stack` because R's call stack is shallow.

## Complexity
| Operation | Time |
|---|---|
| `push` | amortised O(1) |
| `pop`, `peek`, `size`, `is_empty` | O(1) |

## API
| Method | Returns |
|---|---|
| `Stack$new()` | empty stack |
| `push(x)` | `NULL` (invisible) |
| `pop()`, `peek()` | top value; `tutorial_empty_error` when empty |
| `size()` | integer |
| `is_empty()` | `TRUE`/`FALSE` |

## Usage
```r
source("load_all.R")
s <- Stack$new()
for (ch in c("(", "[")) s$push(ch)
s$peek()  # "["
s$pop()   # "["
s$size()  # 1
```

## Common mistakes
* Popping an empty stack without checking; here it signals
  `tutorial_empty_error`, catch it with `tryCatch(..., tutorial_empty_error = ...)`.
* Implementing the stack as "remove the first element" of a vector (`x[-1]`),
  which copies the whole vector: O(n) per pop.
* Keeping popped values referenced in the backing list (a memory leak); the
  slot is cleared on `pop`.

## How to run
[`stack.R`](stack.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/stack/stack.R
```
