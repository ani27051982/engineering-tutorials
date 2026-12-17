# Linked lists (R)

Three variants, one file and one R6 class each:

| Variant | File | Class |
|---|---|---|
| Singly linked (head + tail) | [`linked_list.R`](linked_list.R) | `LinkedList` |
| [Doubly linked](#doubly-linked-list) | [`linked_list_doubly.R`](linked_list_doubly.R) | `DoublyLinkedList` |
| [Circular, tail pointer only](#circular-linked-list) | [`linked_list_circular.R`](linked_list_circular.R) | `CircularLinkedList` |

# Singly linked list

File: [`linked_list.R`](linked_list.R) · class `LinkedList` (R6)

## Concept
A chain of nodes where each node holds a value and a reference to the next
node. The list keeps a `head` (first node), a `tail` (last node) and a count.
R has no pointers, but **environments are passed by reference**, so each node
is a small environment with fields `value` and `next_node`.

## When to use
* Many insertions/removals at the front, or splicing nodes without shifting.
* You do not need access by position.
* Avoid it for random access or when cache-friendly scans matter (use an array).

## Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `peek_front`, `size` | O(1) |
| `pop_back` | O(n): with single links we must walk to the node before the tail |
| `find`, `remove(x)`, `reverse`, `to_list` | O(n) |

`reverse` uses O(1) extra space: it flips the `next_node` pointers in place.

## API
| Method | Returns |
|---|---|
| `push_front(x)`, `push_back(x)`, `reverse()` | `NULL` (invisible) |
| `pop_front()`, `pop_back()`, `peek_front()` | a value; `tutorial_empty_error` when empty |
| `find(x)` | 0-based position of the first match or `-1` |
| `remove(x)` | `TRUE` if the first match was unlinked, else `FALSE` |
| `size()` | integer |
| `to_list()` | values head to tail as an R list |

## Usage
```r
source("load_all.R")
lst <- LinkedList$new()
lst$push_back(2); lst$push_front(1); lst$push_back(3)
lst$find(3)       # 2
lst$reverse()
unlist(lst$to_list())  # 3 2 1
lst$pop_back()    # 1
```

## Common mistakes
* **Forgetting to reset `tail`** when the last node is popped or removed; the
  next `push_back` then attaches to a node that is no longer in the list.
* Losing the rest of the list in `reverse` by overwriting `next_node` before
  saving it.
* Using `next` as a field name: it is a reserved word in R.
* Comparing nodes with `==`; use `identical()` to ask "is this the same node?".

---------------------------------------------------------------------------

# Doubly linked list

File: [`linked_list_doubly.R`](linked_list_doubly.R) · class `DoublyLinkedList` (R6)

## Concept
Every node holds `value`, `prev_node` and `next_node`; the list keeps `head`,
`tail` and a count. The extra back link makes everything at the tail O(1)
(`pop_back` no longer walks the list) and lets a walk start from whichever
end is nearer.

```
NULL <- [1] <-> [2] <-> [3] -> NULL
        head            tail
```

Invariants: `head$prev_node` and `tail$next_node` are `NULL`; for every node
`n$next_node$prev_node` is `n` again; head and tail are both `NULL` exactly
when the list is empty.

## How it works
* **push_front / push_back**: link the new node to the old end in both
  directions, then move `head`/`tail`. On an empty list the new node is both.
* **unlink(node)** (used by every removal): point the predecessor's
  `next_node` at the successor and the successor's `prev_node` at the
  predecessor; a missing neighbour means the node was an end, so update
  `head` or `tail` instead. Removing the only node therefore clears both.
* **get / insert / remove_at(i)**: walk from the head if `i < n/2`, else from
  the tail, so the walk is at most n/2 long.
* **insert(i, x)** in the middle sets four links: `node$prev_node`,
  `node$next_node`, `before$next_node` and `after$prev_node`.
* **reverse**: swap `prev_node`/`next_node` in every node, then swap `head`
  and `tail`.

## Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `pop_back`, `peek_front`, `peek_back`, `size` | O(1) |
| `get(i)`, `insert(i, x)`, `remove_at(i)` | O(min(i, n − i)) |
| `find`, `remove(x)`, `reverse`, `to_list`, `to_list_reverse` | O(n) |

Space: one value and two links per node.

## When to use / when not
* Use it for a deque or an LRU cache (remove a node you hold a reference to in
  O(1)), or whenever you need to walk and edit in both directions.
* Prefer the [`Deque`](../queue/README.md#deque) (circular buffer) when you only
  touch the ends: no per-node allocation and better locality. Prefer a vector
  when you need random access.

## API
| Method | Returns |
|---|---|
| `push_front(x)`, `push_back(x)`, `insert(i, x)`, `reverse()` | `NULL` (invisible) |
| `pop_front()`, `pop_back()`, `peek_front()`, `peek_back()` | a value; `tutorial_empty_error` when empty |
| `get(i)`, `remove_at(i)` | a value; `tutorial_index_error` unless `0 <= i < size` |
| `insert(i, x)` | `tutorial_index_error` unless `0 <= i <= size` (`i == size` appends) |
| `find(x)` | 0-based position of the first match or `-1` |
| `remove(x)` | `TRUE` if the first match was removed |
| `size()`, `to_list()`, `to_list_reverse()` | integer, values head→tail, values tail→head (walking `prev_node`) |

## Usage
```r
source("load_all.R")
lst <- DoublyLinkedList$new()
lst$push_back(1); lst$push_back(3)
lst$insert(1, 2)
unlist(lst$to_list())          # 1 2 3
unlist(lst$to_list_reverse())  # 3 2 1
lst$pop_back()                 # 3
lst$remove_at(0)               # 1
```

## Common mistakes
* **Forgetting one of the four links on insert** (usually `after$prev_node`):
  `to_list()` still looks right, `to_list_reverse()` skips the new node.
  That is why the tests always check both directions.
* Popping the last node and clearing only `head` (or only `tail`).
* Reversing the nodes but not swapping `head` and `tail`.

---------------------------------------------------------------------------

# Circular linked list

File: [`linked_list_circular.R`](linked_list_circular.R) · class `CircularLinkedList` (R6)

## Concept
A singly linked list whose last node links back to the first. The class keeps
**only a `tail` pointer**: `tail$next_node` is the head, so both ends are one
step away. Nodes are the same `new_list_node()` environments as the singly
linked list.

```
     +---------------------------+
     v                           |
   [1] -> [2] -> [3] -> [4] -> [5]
   head                        tail
```

Invariants: `tail` is `NULL` exactly when the ring is empty; a single node
points to itself; walking `count` steps from the head returns to the head.
There is no `NULL` link anywhere in a non-empty ring, so every loop is
bounded by the count.

## How it works
* **push_front(x)**: insert the node between `tail` and the head.
* **push_back(x)**: `push_front(x)`, then move `tail` one step forward: the
  new node becomes the tail. O(1) with no special case.
* **pop_front()**: unlink `tail$next_node`; when it was the only node, set
  `tail` to `NULL`.
* **rotate(k)**: move `tail` forward `k mod size` steps; no node changes.
  `[1,2,3,4,5]` rotate 2 → `[3,4,5,1,2]`.
* **cycle(n)**: the first `n` values walking from the head, wrapping round
  (`[1,2,3]`, 7 → `1 2 3 1 2 3 1`).
* **josephus(k)**: counting from the head (which counts as 1), remove every
  k-th node; counting restarts after the removed node. Values 1..7 with
  k = 3 come out as `3 6 2 7 5 1 4`; the ring is empty afterwards.

## Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `peek_front`, `peek_back`, `size` | O(1) |
| `rotate(k)` | O(k mod n) |
| `cycle(n)` | O(n) for n values |
| `find`, `remove`, `to_list` | O(n) |
| `josephus(k)` | O(n·k) |

## When to use / when not
* Round-robin scheduling, turn order in games, buffers that are naturally
  circular, the Josephus problem.
* Not for random access, and not when you need to remove at the tail often
  (single links: the tail's predecessor is a walk away).

## API
| Method | Returns |
|---|---|
| `push_front(x)`, `push_back(x)` | `NULL` (invisible) |
| `pop_front()`, `peek_front()`, `peek_back()` | a value; `tutorial_empty_error` when empty |
| `rotate(k)` | `NULL`; `tutorial_value_error` if `k < 0` (even when empty) |
| `cycle(n)` | list of `n` values; `tutorial_value_error` if `n < 0` |
| `find(x)`, `remove(x)` | position from the head or `-1`; `TRUE`/`FALSE` |
| `josephus(k)` | values in elimination order; `tutorial_value_error` if `k < 1` |
| `size()`, `to_list()` | integer; values from the head once round |

## Usage
```r
source("load_all.R")
ring <- CircularLinkedList$new()
for (x in 1:5) ring$push_back(x)
ring$rotate(2)
unlist(ring$to_list())      # 3 4 5 1 2
unlist(ring$cycle(7))       # 3 4 5 1 2 3 4
unlist(ring$josephus(2))    # 4 1 3 2 5; the ring is now empty
```

## Common mistakes
* Looping `while (!is.null(node))`: in a ring that never ends. Bound every
  loop by the count.
* Removing the tail node without moving `tail` back to its predecessor.
* Forgetting that a one-node ring points to itself (and that popping it must
  set `tail` to `NULL`).
* `rotate(k)` stepping `k` times instead of `k mod size` times.

## How to run
[`linked_list.R`](linked_list.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/linkedlist/linked_list.R
```

## Related lessons
* [Queue and deque](../queue/README.md): the same operations on a circular buffer.
* [Stack](../stack/README.md), [dynamic array](../array/README.md).
* An integration test runs `Deque`, `DoublyLinkedList` and `CircularLinkedList`
  side by side on random operations
  ([`test-datastructures_linkedlist_queue_variants.R`](../../tests/integration/test-datastructures_linkedlist_queue_variants.R)).
