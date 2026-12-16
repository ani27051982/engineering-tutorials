# Queue on a circular buffer (`Queue`)

## Concept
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

## When to use it
* Breadth-first search (the graph lesson uses this exact class), task scheduling,
  buffering streams, rate limiting windows.
* In production Python use `collections.deque`; this class exists to show how it works.

## Complexity
| Operation | Time |
|---|---|
| `enqueue` | amortised O(1) (O(n) when it grows) |
| `dequeue`, `peek`, `size`, `is_empty` | O(1) |

## API
| Method | Returns | Errors |
|---|---|---|
| `enqueue(x)` | `None` | |
| `dequeue()` | front element | `IndexError` when empty |
| `peek()` | front element, not removed | `IndexError` when empty |
| `size()` | `int` | |
| `is_empty()` | `bool` | |
| `capacity()`, `to_list()` | buffer length, elements front to back (teaching helpers) | |

## Usage
```python
from datastructures.queue import Queue

q: Queue[str] = Queue()
for job in ["a", "b", "c"]:
    q.enqueue(job)
assert q.dequeue() == "a" and q.peek() == "b" and q.size() == 2
```

## Common mistakes
* Implementing `dequeue` with `list.pop(0)`: O(n) per call.
* **Wrap-then-grow bug**: copying the old buffer into the new one slot by slot keeps
  the wrapped layout, so after growing the order is scrambled. Copy in logical order
  (`(head + i) % old_capacity`). A named regression test guards this.
* Computing the back as `head + count` without `% capacity`.
* Confusing "full" (`count == capacity`) with "empty" (`count == 0`) when tracking only head/tail indexes; keeping `count` avoids the ambiguity.
