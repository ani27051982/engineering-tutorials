# Queue and deque on a circular buffer (R)

| Variant | File | Class |
|---|---|---|
| FIFO queue | [`queue.R`](queue.R) | `Queue` |
| [Double-ended queue](#deque) | [`deque.R`](deque.R) | `Deque` |

# Queue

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

---------------------------------------------------------------------------

# Deque

File: [`deque.R`](deque.R) · class `Deque` (R6)

## Concept
A **double-ended queue**: push and pop at both the front and the back in O(1).
It uses the same circular buffer as `Queue` (a list of `capacity` slots, the
front's slot `head` and a `count`), with one more move: the front can step
*backwards*.

Element `i` (0-based from the front) lives in slot `(head + i) mod capacity`,
so the back is at `(head + count - 1) mod capacity`.

## How it works
1. **push_back(x)**: if full, grow; write slot `(head + count) mod capacity`; `count + 1`.
2. **push_front(x)**: if full, grow; `head <- (head - 1) mod capacity`, write
   slot `head`; `count + 1`. The modulo must be **floored**: from slot 0 the
   front wraps to the last slot. R's `%%` is floored (`-1 %% 4` is `3`);
   C, Java, JavaScript and Go's `%` would give `-1`.
3. **pop_front()**: read slot `head`, clear it, `head <- (head + 1) mod capacity`.
4. **pop_back()**: read slot `(head + count - 1) mod capacity`, clear it.
5. **grow**: capacity starts at **4** and doubles when a push finds the
   buffer full. The elements are copied in *logical* order into slots
   `0..count-1` and `head` becomes 0. It never shrinks.

```
capacity 4, after push_back(3), push_front(2), push_front(1), push_back(4):
slots = [ 3 | 4 | 1 | 2 ]   head = 2   deque = 1 2 3 4   (wrapped)
push_front(0): full, so grow to 8 and unroll, then push:
slots = [ 1 | 2 | 3 | 4 | _ | _ | _ | 0 ]   head = 7   deque = 0 1 2 3 4
```

## Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back` | amortised O(1) (a growing push is O(n)) |
| `pop_front`, `pop_back`, `peek_front`, `peek_back`, `get(i)` | O(1) |
| `size`, `is_empty`, `capacity` | O(1) |
| `to_list` | O(n) |

## When to use / when not
* Sliding-window algorithms (monotonic deque), undo history with a limit,
  work-stealing schedulers, BFS variants (0-1 BFS) that push at both ends.
* Unlike a linked list it gives O(1) `get(i)`. Not suited to inserting in the
  middle (use a linked list) or to priority order (use a heap).

## API
| Method | Returns |
|---|---|
| `Deque$new()` | empty deque, capacity 4 |
| `push_front(x)`, `push_back(x)` | `NULL` (invisible) |
| `pop_front()`, `pop_back()`, `peek_front()`, `peek_back()` | a value; `tutorial_empty_error` when empty |
| `get(i)` | i-th value from the front; `tutorial_index_error` unless `0 <= i < size` |
| `size()`, `is_empty()`, `capacity()` | integer, logical, integer |
| `to_list()` | values front to back |

## Usage
```r
source("load_all.R")
d <- Deque$new()
d$push_back(2); d$push_front(1); d$push_back(3)
unlist(d$to_list())   # 1 2 3
d$get(2)              # 3
d$pop_back()          # 3
d$pop_front()         # 1
d$capacity()          # 4
```

## Common mistakes
* **Truncating modulo** for `head - 1`: gives slot `-1` (in R an index of 0
  silently selects nothing). R's `%%` is already floored.
* **Growing by copying the raw buffer** while it is wrapped: the front segment
  ends up behind the back segment. Copy in logical order from `head`.
* `pop_back` reading slot `head + count` instead of `head + count - 1`.
* The same R lazy-evaluation detail as `Queue`: `write_slot()` forces its
  arguments before detaching the list.

## How to run
[`queue.R`](queue.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/queue/queue.R
```

## Related lessons
* [Doubly linked list](../linkedlist/README.md#doubly-linked-list): the same
  interface with nodes instead of a buffer.
* [Stack](../stack/README.md); the [heap](../heap/README.md) for priority order.
