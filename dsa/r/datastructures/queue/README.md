# Queue on a circular buffer (R)

File: [`queue.R`](queue.R) · class `Queue` (R6)

## Concept
First in, first out (FIFO). A **circular buffer** stores the elements in a
fixed-size list plus two numbers: `head` (position of the front element) and
`count`. The back is at `(head + count - 1) mod capacity`, so the buffer
"wraps around" and no element ever moves when you dequeue. When the buffer is
full, it doubles and the wrapped contents are **unrolled** into order.

```
before: slots = [ 5 | _ | 3 | 4 ]   head = 3, count = 3   queue (front..back) = 3 4 5
enqueue(6), enqueue(7): the buffer is full, so it doubles and unrolls
after:  slots = [ 3 | 4 | 5 | 6 | 7 | _ | _ | _ ]   head = 1, count = 5
```
(Positions inside the class are 1-based because they index an R list.)

## When to use
* Breadth-first search (the bfs and Kahn topological sort lessons use this `Queue`), task scheduling,
  buffering producer/consumer data.
* Prefer it over `x <- x[-1]` on an R vector, which copies everything on each dequeue.

## Complexity
| Operation | Time |
|---|---|
| `enqueue` | amortised O(1) |
| `dequeue`, `peek`, `size`, `is_empty` | O(1) |
| `to_list` | O(n) |

## API
| Method | Returns |
|---|---|
| `Queue$new(initial_capacity = 4)` | empty queue |
| `enqueue(x)` | `NULL` (invisible) |
| `dequeue()`, `peek()` | front value; `tutorial_empty_error` when empty |
| `size()`, `is_empty()` | integer, logical |
| `to_list()` | values front to back (for inspection and tests) |

## Usage
```r
source("load_all.R")
q <- Queue$new()
for (x in 1:3) q$enqueue(x)
q$dequeue()  # 1
q$peek()     # 2
q$size()     # 2
```

## Common mistakes
* **Wrap-then-grow bug:** copying the raw buffer into the bigger one keeps the
  physical order, so the wrapped back half ends up in front of the front half.
  Copy in *logical* order, starting at `head` (guarded by a named regression test).
* Forgetting the modulo when advancing `head`.
* Telling "full" from "empty" with `head == tail` alone; keeping `count` avoids that ambiguity.
* **R lazy evaluation:** the private `write_slot()` helper calls `force(pos)`
  before detaching the list, because `pos` may be an unevaluated expression that
  reads the list.
