# Linked lists (`LinkedList`, `DoublyLinkedList`, `CircularLinkedList`)

This folder holds three variants, one file each:

| Variant | File | Import |
|---|---|---|
| Singly linked list | `linked_list.py` | `from datastructures.linkedlist import LinkedList` |
| Doubly linked list | `doubly_linked_list.py` | `from datastructures.linkedlist.doubly_linked_list import DoublyLinkedList` |
| Circular linked list | `circular_linked_list.py` | `from datastructures.linkedlist.circular_linked_list import CircularLinkedList` |

The singly list comes first; the [doubly](#doubly-linked-list-doublylinkedlist) and
[circular](#circular-linked-list-circularlinkedlist) variants follow.

## Singly linked list (`LinkedList`)

### Concept
A chain of nodes, each holding a value and a pointer to the next node. We keep
both a **head** (first node) and a **tail** (last node) pointer so that adding at
either end is O(1).

Invariant: `head is None` ⇔ `tail is None` ⇔ `size == 0`, and `tail.next is None`.

### When to use it
* Many insertions/removals at the front, or splicing nodes you already hold.
* A building block for stacks, queues, hash-table buckets, LRU caches.
* Avoid it for random access by index (O(n)) or when memory locality matters.

### Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `peek_front`, `size` | O(1) |
| `pop_back` | O(n) (must find the node before the tail) |
| `find`, `remove`, `reverse`, `to_list` | O(n) |

`reverse` uses O(1) extra space: it flips every `next` pointer in a single pass.

### API
| Method | Returns | Errors |
|---|---|---|
| `push_front(x)`, `push_back(x)` | `None` | |
| `pop_front()`, `pop_back()`, `peek_front()` | value | `IndexError` when empty |
| `find(x)` | index of first match or `-1` | |
| `remove(x)` | `True` if the first match was removed | |
| `reverse()` | `None` (in place) | |
| `size()`, `to_list()` | `int`, new `list` | |

### Usage
```python
from datastructures.linkedlist import LinkedList

lst: LinkedList[int] = LinkedList()
lst.push_back(2); lst.push_front(1); lst.push_back(3)   # 1 -> 2 -> 3
lst.reverse()                                            # 3 -> 2 -> 1
assert lst.find(1) == 2 and lst.remove(2) is True
assert lst.to_list() == [3, 1]
```

### Common mistakes
* Not resetting `tail` when the last node is removed: the next `push_back` links onto a detached node and disappears.
* Not moving `tail` when `remove(x)` deletes the last node.
* Losing the rest of the list in `reverse` by overwriting `node.next` before saving it.
* Forgetting that `reverse` also swaps the roles of head and tail.

## Doubly linked list (`DoublyLinkedList`)

### Concept
Every node links to BOTH neighbours (`prev` and `next`), and the list keeps `head`,
`tail` and a size. The second link makes removal at either end O(1) (the singly
list's `pop_back` is O(n)) and lets index operations walk from the nearer end.

Invariants: `head.prev` and `tail.next` are `None`; `n.next.prev is n` for every node;
`head` and `tail` are both `None` exactly when the list is empty.

```
None <- [1] <-> [2] <-> [3] -> None
        head            tail
```

How the operations work:
1. `insert(i, x)` in the middle: find the node now at `i` (walking from the nearer end),
   then set **four** links: the new node's `prev`/`next`, `before.next` and `after.prev`.
2. Unlinking a node fixes its neighbours' links, or `head`/`tail` when it sits at an end;
   unlinking the only node therefore clears both.
3. `reverse()` swaps `prev` and `next` in every node, then swaps `head` and `tail`.
4. `to_list_reverse()` walks the `prev` links from the tail: the only outside view of
   them, so the tests use it to catch half-updated links.

### When to use it
* Deques, LRU caches (move a node to the front in O(1) when you hold it), browser
  history, text editors' line lists, undo stacks you can walk both ways.
* Costs one extra pointer per node and twice the link bookkeeping.

### Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `pop_back`, `peek_front`, `peek_back`, `size` | O(1) |
| `get`, `insert`, `remove_at` | O(min(i, n - i)) |
| `find`, `remove`, `reverse`, `to_list`, `to_list_reverse` | O(n) |

### API
| Method | Returns | Errors |
|---|---|---|
| `push_front(x)`, `push_back(x)` | `None` | |
| `pop_front()`, `pop_back()`, `peek_front()`, `peek_back()` | value | `IndexError` when empty |
| `get(i)` | value at `i` | `IndexError` unless `0 <= i < size` |
| `insert(i, x)` | `None`; afterwards `get(i) == x` (`i == size` appends) | `IndexError` unless `0 <= i <= size` |
| `remove_at(i)` | removed value | `IndexError` unless `0 <= i < size` |
| `find(x)` | index of first match or `-1` | |
| `remove(x)` | `True` if the first match was removed | |
| `reverse()` | `None` (in place) | |
| `size()`, `to_list()`, `to_list_reverse()` | `int`, values head to tail, tail to head | |

### Usage
```python
from datastructures.linkedlist.doubly_linked_list import DoublyLinkedList

lst = DoublyLinkedList()
for v in [1, 2, 4]:
    lst.push_back(v)
lst.insert(2, 3)                                  # 1 <-> 2 <-> 3 <-> 4
assert lst.to_list_reverse() == [4, 3, 2, 1]
assert lst.pop_back() == 4 and lst.remove_at(0) == 1
lst.reverse()
assert lst.to_list() == [3, 2] and lst.peek_front() == 3
```

### Common mistakes
* Popping the only node and clearing just one of `head`/`tail`.
* Inserting in the middle and forgetting `after.prev = node`: forward walks look fine,
  backward walks skip the node.
* Reversing the links but not swapping `head` and `tail`.

## Circular linked list (`CircularLinkedList`)

### Concept
A singly linked list whose last node points back to the first: a **ring**. Only a
`tail` pointer is kept, because `tail.next` *is* the head, so one pointer reaches both
ends in O(1). Empty means `tail is None`; a single node points to itself.

```
     +-> [1] -> [2] -> [3] --+
     |                 tail  |
     +-----------------------+
```

How the operations work:
1. `push_front(x)`: splice the node in after the tail. `push_back(x)`: the same, then
   move `tail` one step forward onto the new node.
2. `rotate(k)`: move `tail` forward `k mod size` steps; nothing is copied
   (`[1,2,3,4,5]` rotate 2 -> `[3,4,5,1,2]`).
3. `cycle(n)`: walk `n` steps from the head, wrapping around (`[1,2,3]`, 7 -> `[1,2,3,1,2,3,1]`).
4. `josephus(k)`: counting starts at the head (which counts as 1), the k-th node is
   removed and counting restarts after it, until the ring is empty
   (values 1..7, k = 3 -> `[3, 6, 2, 7, 5, 1, 4]`).
5. Removing the tail makes its predecessor the new tail.

### When to use it
* Round-robin scheduling, rotating buffers, turn order in games, the Josephus problem.
* A ring has no `None` at the end: every loop must count `size` steps.

### Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `peek_front`, `peek_back`, `size` | O(1) |
| `rotate(k)` | O(k mod n) |
| `cycle(n)` | O(n) for n values |
| `find`, `remove`, `to_list` | O(n) |
| `josephus(k)` | O(n k) |

### API
| Method | Returns | Errors |
|---|---|---|
| `push_front(x)`, `push_back(x)` | `None` | |
| `pop_front()`, `peek_front()`, `peek_back()` | value | `IndexError` when empty |
| `rotate(k)` | `None`; no-op on an empty ring | `ValueError` if `k < 0` |
| `cycle(n)` | first `n` values walking from the head | `ValueError` if `n < 0` |
| `find(x)`, `remove(x)` | index or `-1`; `True` if removed | |
| `josephus(k)` | values in elimination order; the ring is empty afterwards | `ValueError` if `k < 1` |
| `size()`, `to_list()` | `int`, values from the head once round | |

### Usage
```python
from datastructures.linkedlist.circular_linked_list import CircularLinkedList

ring = CircularLinkedList()
for v in range(1, 6):
    ring.push_back(v)
ring.rotate(2)
assert ring.to_list() == [3, 4, 5, 1, 2] and ring.peek_back() == 2
assert ring.cycle(7) == [3, 4, 5, 1, 2, 3, 4]
assert ring.josephus(2) == [4, 1, 3, 2, 5] and ring.size() == 0
```

### Common mistakes
* Looping `while node is not None` on a ring: it never ends.
* Removing the tail without moving `tail` back to its predecessor.
* Forgetting that a single node must point to itself, and that popping it empties the ring.
* Rotating `k` steps instead of `k mod size`.

## How to run
Run the demo in `main()` at the end of `linked_list.py`; it prints each step of the lesson, the doubly linked and circular lists included. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.linkedlist.linked_list
```

## Related lessons
[stack](../stack/README.md), [queue](../queue/README.md) (deque), [array](../array/README.md),
[hashtable](../hashtable/README.md) (chains).
