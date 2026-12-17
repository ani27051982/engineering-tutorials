# Queues (`CircularQueue<T>`, `CircularDeque<T>`)

Two variants live in this folder, each its own class:

| Class | Ends | Highlights |
|---|---|---|
| [`CircularQueue<T>`](#queue-circularqueuet) | add at the back, remove at the front (FIFO) | ring buffer, unroll on grow |
| [`CircularDeque<T>`](#deque-circulardequet) | add and remove at **both** ends | the head can also move backwards, wrapping below 0 |

## Queue (`CircularQueue<T>`)

First in, first out (FIFO), implemented as a **circular buffer** (ring buffer): an array, a
`head` index (the oldest element) and a `count`. The back of the queue is at
`(head + count) % capacity`, so it wraps around to the start of the array instead of
shifting elements.

```
capacity 4, after enqueue 1,2,3 / dequeue, dequeue / enqueue 4,5:
index:  0   1   2   3
value: [4] [5] [3] [ ]     head = 2, count = 3   -> queue order 3, 4, 5
```

### When to use it
- Breadth-first search (`algorithms/graphtraversal/bfs` and `algorithms/graphordering/topologicalsortkahn` run on this class), task scheduling, buffering
  between a producer and a consumer.
- In production Java use `ArrayDeque` (`offer`/`poll`).

### Complexity
| Operation | Time |
|---|---|
| `enqueue` | amortised O(1) (doubles when full) |
| `dequeue`, `peek`, `size`, `isEmpty` | O(1) |
| Space | O(n) |

### API
| Method | Behaviour |
|---|---|
| `enqueue(x)` | add at the back |
| `dequeue()` | remove and return the front; `NoSuchElementException` if empty |
| `peek()` | front without removing; `NoSuchElementException` if empty |
| `size()`, `isEmpty()`, `capacity()` | |

### Usage
```java
CircularQueue<String> jobs = new CircularQueue<>();
jobs.enqueue("build");
jobs.enqueue("test");
String next = jobs.dequeue(); // "build"
```

### Growing a wrapped buffer
When the buffer is full and wrapped (`head > 0`), copying the array as-is keeps the wrapped
layout in a bigger array where the wrap point is now wrong. `grow()` instead "unrolls" the
elements oldest-first into slots `0..count-1` and resets `head = 0`. The regression suite has a
named test for this bug.

### Common mistakes
- Shifting all elements on `dequeue` (makes it O(n); that is a list, not a ring buffer).
- Copying a wrapped buffer with `Arrays.copyOf` when growing (order breaks).
- Confusing "full" and "empty": with `head == tail` indices both look the same; keeping a
  `count` avoids the ambiguity.

## Deque (`CircularDeque<T>`)

A double-ended queue: push, pop and peek at both the front and the back in O(1), on the same
kind of circular buffer. Element i (counted from the front) lives at
`buf[(head + i) mod capacity]`; the back is at `(head + size − 1) mod capacity`.

```
capacity 4: pushBack 3, pushBack 4, pushFront 2, pushFront 1
index:  0   1   2   3
value: [3] [4] [1] [2]     head = 2, size = 4   -> deque order 1, 2, 3, 4
```

### How it works
1. `pushBack(x)`: write at `(head + size) mod capacity`, `size++`.
2. `pushFront(x)`: step the head back first, `head = floorMod(head − 1, capacity)`, then write
   there. Java's `%` keeps the sign (`-1 % 4 == -1`), so `Math.floorMod` is what wraps 0 to
   `capacity − 1`.
3. `popFront`: read `buf[head]`, clear it, `head = (head + 1) mod capacity`. `popBack`: read the
   back slot, clear it, `size--` (the head does not move).
4. A push that finds the buffer full doubles the capacity (starting at 4) and copies the
   elements **in logical order** into slots `0..size−1`, `head = 0`. It never shrinks.

### Complexity
| Operation | Time |
|---|---|
| `pushFront`, `pushBack` | amortised O(1) (O(n) when growing) |
| `popFront`, `popBack`, `peekFront`, `peekBack`, `get`, `size`, `isEmpty`, `capacity` | O(1) |
| `toList` | O(n) |
| Space | O(n) |

### API
| Method | Behaviour |
|---|---|
| `pushFront(x)`, `pushBack(x)` | |
| `popFront()`, `popBack()`, `peekFront()`, `peekBack()` | `NoSuchElementException` when empty |
| `get(i)` | i-th from the front; `IndexOutOfBoundsException` unless `0 ≤ i < size` |
| `size()`, `isEmpty()`, `capacity()`, `toList()` | |

### Usage
```java
CircularDeque<Integer> d = new CircularDeque<>();
d.pushBack(2);
d.pushFront(1);
d.pushBack(3);           // [1, 2, 3]
d.popBack();             // 3
d.popFront();            // 1
```

### When to use it
Sliding-window maximum/minimum (monotonic deque), 0-1 BFS, undo histories with a size limit,
work-stealing schedulers, or as a stack and a queue at once. In production use `ArrayDeque`.

### Common mistakes
- `(head - 1) % capacity` instead of `floorMod`: the head becomes −1.
- Growing by copying the raw array while the contents wrap (order breaks).
- Reading the back at `size − 1` instead of `(head + size − 1) mod capacity`.
- Moving the head in `popBack`.

## How to run
`CircularQueue` has a `main` that demonstrates this lesson (it covers `CircularDeque` too) and
prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.queue.CircularQueue
# or, without make:
mvn -q compile && java -cp target/classes datastructures.queue.CircularQueue
```

## Related lessons
[stack](../stack/README.md), [linkedlist](../linkedlist/README.md) (doubly linked list: the
pointer-based deque), [bfs](../../algorithms/graphtraversal/bfs/README.md).
