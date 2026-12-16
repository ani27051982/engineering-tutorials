# Queue (`CircularQueue<T>`)

First in, first out (FIFO), implemented as a **circular buffer** (ring buffer): an array, a
`head` index (the oldest element) and a `count`. The back of the queue is at
`(head + count) % capacity`, so it wraps around to the start of the array instead of
shifting elements.

```
capacity 4, after enqueue 1,2,3 / dequeue, dequeue / enqueue 4,5:
index:  0   1   2   3
value: [4] [5] [3] [ ]     head = 2, count = 3   -> queue order 3, 4, 5
```

## When to use it
- Breadth-first search (`algorithms/graphtraversal/bfs` and `algorithms/graphordering/topologicalsortkahn` run on this class), task scheduling, buffering
  between a producer and a consumer.
- In production Java use `ArrayDeque` (`offer`/`poll`).

## Complexity
| Operation | Time |
|---|---|
| `enqueue` | amortised O(1) (doubles when full) |
| `dequeue`, `peek`, `size`, `isEmpty` | O(1) |
| Space | O(n) |

## API
| Method | Behaviour |
|---|---|
| `enqueue(x)` | add at the back |
| `dequeue()` | remove and return the front; `NoSuchElementException` if empty |
| `peek()` | front without removing; `NoSuchElementException` if empty |
| `size()`, `isEmpty()`, `capacity()` | |

## Usage
```java
CircularQueue<String> jobs = new CircularQueue<>();
jobs.enqueue("build");
jobs.enqueue("test");
String next = jobs.dequeue(); // "build"
```

## Growing a wrapped buffer
When the buffer is full and wrapped (`head > 0`), copying the array as-is keeps the wrapped
layout in a bigger array where the wrap point is now wrong. `grow()` instead "unrolls" the
elements oldest-first into slots `0..count-1` and resets `head = 0`. The regression suite has a
named test for this bug.

## Common mistakes
- Shifting all elements on `dequeue` (makes it O(n); that is a list, not a ring buffer).
- Copying a wrapped buffer with `Arrays.copyOf` when growing (order breaks).
- Confusing "full" and "empty": with `head == tail` indices both look the same; keeping a
  `count` avoids the ambiguity.
