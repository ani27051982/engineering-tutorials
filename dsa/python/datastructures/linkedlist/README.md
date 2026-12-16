# Singly linked list (`LinkedList`)

## Concept
A chain of nodes, each holding a value and a pointer to the next node. We keep
both a **head** (first node) and a **tail** (last node) pointer so that adding at
either end is O(1).

Invariant: `head is None` ⇔ `tail is None` ⇔ `size == 0`, and `tail.next is None`.

## When to use it
* Many insertions/removals at the front, or splicing nodes you already hold.
* A building block for stacks, queues, hash-table buckets, LRU caches.
* Avoid it for random access by index (O(n)) or when memory locality matters.

## Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `peek_front`, `size` | O(1) |
| `pop_back` | O(n) (must find the node before the tail) |
| `find`, `remove`, `reverse`, `to_list` | O(n) |

`reverse` uses O(1) extra space: it flips every `next` pointer in a single pass.

## API
| Method | Returns | Errors |
|---|---|---|
| `push_front(x)`, `push_back(x)` | `None` | |
| `pop_front()`, `pop_back()`, `peek_front()` | value | `IndexError` when empty |
| `find(x)` | index of first match or `-1` | |
| `remove(x)` | `True` if the first match was removed | |
| `reverse()` | `None` (in place) | |
| `size()`, `to_list()` | `int`, new `list` | |

## Usage
```python
from datastructures.linkedlist import LinkedList

lst: LinkedList[int] = LinkedList()
lst.push_back(2); lst.push_front(1); lst.push_back(3)   # 1 -> 2 -> 3
lst.reverse()                                            # 3 -> 2 -> 1
assert lst.find(1) == 2 and lst.remove(2) is True
assert lst.to_list() == [3, 1]
```

## Common mistakes
* Not resetting `tail` when the last node is removed: the next `push_back` links onto a detached node and disappears.
* Not moving `tail` when `remove(x)` deletes the last node.
* Losing the rest of the list in `reverse` by overwriting `node.next` before saving it.
* Forgetting that `reverse` also swaps the roles of head and tail.
