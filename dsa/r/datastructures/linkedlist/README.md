# Singly linked list (R)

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
