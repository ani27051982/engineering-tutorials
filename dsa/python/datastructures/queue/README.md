# Queues on a circular buffer (`Queue`, `Deque`)

This folder holds two variants, one file each:

| Variant | File | Import |
|---|---|---|
| FIFO queue | `circular_queue.py` | `from datastructures.queue import Queue` |
| Double-ended queue | `deque.py` | `from datastructures.queue.deque import Deque` |

The [deque](#double-ended-queue-deque) section follows the FIFO queue.

## FIFO queue (`Queue`)

### Concept
First in, first out (FIFO). The queue keeps a fixed-size array, a `head` index
(front element) and a `count`. The back is at `(head + count) % capacity`, so
when the back reaches the end of the array it **wraps around** to index 0.
Dequeuing just moves `head` forward; nothing shifts.

```
capacity 4, after enqueue 1,2,3,4 / dequeue, dequeue / enqueue 5,6:
index:   0   1   2   3
buffer: [5] [6] [3] [4]        head = 2, count = 4, logical order 3 4 5 6
```

When the buffer is full we **double** it and **unroll** the wrapped part: copy
elements in logical order into slots `0..count-1` and set `head = 0`.

### When to use it
* Breadth-first search (the graph lesson uses this exact class), task scheduling,
  buffering streams, rate limiting windows.
* In production Python use `collections.deque`; this class exists to show how it works.

### Complexity
| Operation | Time |
|---|---|
| `enqueue` | amortised O(1) (O(n) when it grows) |
| `dequeue`, `peek`, `size`, `is_empty` | O(1) |

### API
| Method | Returns | Errors |
|---|---|---|
| `enqueue(x)` | `None` | |
| `dequeue()` | front element | `IndexError` when empty |
| `peek()` | front element, not removed | `IndexError` when empty |
| `size()` | `int` | |
| `is_empty()` | `bool` | |
| `capacity()`, `to_list()` | buffer length, elements front to back (teaching helpers) | |

### Usage
```python
from datastructures.queue import Queue

q: Queue[str] = Queue()
for job in ["a", "b", "c"]:
    q.enqueue(job)
assert q.dequeue() == "a" and q.peek() == "b" and q.size() == 2
```

### Common mistakes
* Implementing `dequeue` with `list.pop(0)`: O(n) per call.
* **Wrap-then-grow bug**: copying the old buffer into the new one slot by slot keeps
  the wrapped layout, so after growing the order is scrambled. Copy in logical order
  (`(head + i) % old_capacity`). A named regression test guards this.
* Computing the back as `head + count` without `% capacity`.
* Confusing "full" (`count == capacity`) with "empty" (`count == 0`) when tracking only head/tail indexes; keeping `count` avoids the ambiguity.

## Double-ended queue (`Deque`)

### Concept
A deque adds and removes at **both** ends in O(1). It is the same circular buffer as
`Queue`, except that `head` can also move **backwards**: `push_front` does
`head = (head - 1) mod capacity` with a **floored** modulo, so head 0 wraps to the last
slot. Element `i` lives at `buf[(head + i) mod capacity]`, so the back is at
`(head + size - 1) mod capacity`.

```
capacity 4: push_back 3, push_back 4, push_front 2, push_front 1
index:   0   1   2   3
buffer: [3] [4] [1] [2]        head = 2, size = 4, logical order 1 2 3 4
```

Capacity starts at 4 and doubles when a push (at either end) finds the buffer full;
growing copies the elements in logical order into slots `0..size-1` and sets `head = 0`.
It never shrinks.

### When to use it
* Sliding-window maximum, 0-1 BFS, undo/redo with a bounded history, work-stealing
  schedulers, palindromes; anything that needs a stack and a queue at once.
* In production Python use `collections.deque`.

### Complexity
| Operation | Time |
|---|---|
| `push_front`, `push_back` | amortised O(1) (O(n) when it grows) |
| `pop_front`, `pop_back`, `peek_front`, `peek_back`, `get`, `size`, `is_empty`, `capacity` | O(1) |
| `to_list` | O(n) |

### API
| Method | Returns | Errors |
|---|---|---|
| `push_front(x)`, `push_back(x)` | `None` | |
| `pop_front()`, `pop_back()`, `peek_front()`, `peek_back()` | value | `IndexError` when empty |
| `get(i)` | i-th element from the front | `IndexError` unless `0 <= i < size` |
| `size()`, `is_empty()`, `capacity()`, `to_list()` | | |

### Usage
```python
from datastructures.queue.deque import Deque

d = Deque()
d.push_back(2)
d.push_front(1)            # head wraps from 0 to 3
d.push_back(3)
assert d.to_list() == [1, 2, 3] and d.get(1) == 2
assert d.pop_back() == 3 and d.pop_front() == 1
assert d.capacity() == 4
```

### Common mistakes
* `head - 1` with a truncating modulo (C, Java, JavaScript, Go): `-1 % 4 == -1`.
  Use `((head - 1) % cap + cap) % cap`.
* Growing by copying the raw array while the ring is wrapped.
* Reading the back at `head + size` (the first free slot) instead of `head + size - 1`.

## How to run
Run the demo in `main()` at the end of `circular_queue.py`; it prints each step of the lesson, the deque included. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.queue.circular_queue
```

## Related lessons
[stack](../stack/README.md), [linkedlist](../linkedlist/README.md) (doubly linked list, another deque),
[bfs](../../algorithms/graphtraversal/bfs/README.md) (uses `Queue`).
