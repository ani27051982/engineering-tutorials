# Queue on a circular buffer (`Queue`)

First in, first out (FIFO). Implemented as a **circular buffer**: a fixed-size
array, the index `head` of the oldest element and a `count`. Element `k`
(0 = oldest) lives at `(head + k) % capacity`, so dequeuing only moves `head`.

```
capacity 4, after enqueue 1,2,3 / dequeue x2 / enqueue 4,5:
index:  0   1   2   3
value: [4] [5] [3] [ ]      head = 2, count = 3   -> queue order 3, 4, 5 (wrapped)
```

When full, the buffer doubles and the possibly wrapped contents are **unrolled**
into slots `0 .. count-1` of the new array in queue order.

File: [`queue.js`](queue.js)

## When to use it
- Breadth-first search (the graph tutorial's `bfs` uses this class), task
  scheduling, buffering producer/consumer data.
- Do not use `Array#shift()` as a queue for large data: it is O(n) per call.

## Complexity

| Operation | Time |
|---|---|
| `enqueue` | O(1) amortized (O(n) on the rare resize) |
| `dequeue`, `peek`, `size`, `isEmpty` | O(1) |
| Space | O(capacity), starts at 4, doubles, never shrinks |

## API

| Method | Returns | Errors |
|---|---|---|
| `enqueue(x)` | `undefined` | |
| `dequeue()` | front value, removed | `EmptyCollectionError` when empty |
| `peek()` | front value, kept | `EmptyCollectionError` when empty |
| `size()`, `isEmpty()`, `capacity()` | number, boolean, number | |
| `toList()` | front-to-back copy | |

## Usage

```js
import { Queue } from './queue.js';

const q = new Queue();
q.enqueue('a');
q.enqueue('b');
q.dequeue();  // 'a'
q.peek();     // 'b'
```

## Common mistakes
- **Copying slot `i` to slot `i` when growing.** If the contents wrap around, the
  order is scrambled. Copy in queue order: `old[(head + k) % oldCapacity]`
  (guarded by the "wrap around then grow" regression case).
- Computing the tail as `head + count` without `% capacity`.
- Telling "full" from "empty" by `head === tail` alone: both look the same. Keep a `count`.
