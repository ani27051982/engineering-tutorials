# Queues on a circular buffer (`Queue`, `Deque`)

| File | Class | Ends |
|---|---|---|
| [`queue.js`](queue.js) | `Queue` | FIFO: add at the back, remove at the front |
| [`deque.js`](deque.js) | `Deque` | double-ended: add and remove at both ends, O(1) `get(i)` |

## FIFO queue (`Queue`)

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

### When to use it
- Breadth-first search (the graph tutorial's `bfs` uses this class), task
  scheduling, buffering producer/consumer data.
- Do not use `Array#shift()` as a queue for large data: it is O(n) per call.

### Complexity

| Operation | Time |
|---|---|
| `enqueue` | O(1) amortized (O(n) on the rare resize) |
| `dequeue`, `peek`, `size`, `isEmpty` | O(1) |
| Space | O(capacity), starts at 4, doubles, never shrinks |

### API

| Method | Returns | Errors |
|---|---|---|
| `enqueue(x)` | `undefined` | |
| `dequeue()` | front value, removed | `EmptyCollectionError` when empty |
| `peek()` | front value, kept | `EmptyCollectionError` when empty |
| `size()`, `isEmpty()`, `capacity()` | number, boolean, number | |
| `toList()` | front-to-back copy | |

### Usage

```js
import { Queue } from './queue.js';

const q = new Queue();
q.enqueue('a');
q.enqueue('b');
q.dequeue();  // 'a'
q.peek();     // 'b'
```

### Common mistakes (queue)
- **Copying slot `i` to slot `i` when growing.** If the contents wrap around, the
  order is scrambled. Copy in queue order: `old[(head + k) % oldCapacity]`
  (guarded by the "wrap around then grow" regression case).
- Computing the tail as `head + count` without `% capacity`.
- Telling "full" from "empty" by `head === tail` alone: both look the same. Keep a `count`.

## Double-ended queue (`Deque`)

A deque allows push and pop at BOTH ends, so it works as a stack, a queue, or
both at once (sliding-window maximum, palindrome checks, undo with a size cap,
0-1 BFS). This one reuses the queue's circular buffer and adds the front end.

How it works (`cap` = buffer length, element `i` lives at `buf[(head + i) mod cap]`):
1. **pushBack(x)**: write at `(head + count) mod cap`, `count += 1`.
2. **pushFront(x)**: move `head` one slot BACK, `head = (head - 1) floor-mod cap`, write there.
   In JavaScript `-1 % 4 === -1`, so the code uses `((head - 1) % cap + cap) % cap`.
3. **popFront()**: read `buf[head]`, `head = (head + 1) mod cap`, `count -= 1`.
4. **popBack()**: read `buf[(head + count - 1) mod cap]`, `count -= 1`.
5. A push into a full buffer first doubles it, **unrolling** the wrapped contents into slots
   `0 .. count-1` (head = 0). Capacity starts at 4 and never shrinks.

```
capacity 4: pushBack 3, pushBack 4, pushFront 2, pushFront 1
index:  0   1   2   3
value: [3] [4] [1] [2]      head = 2 -> deque order 1, 2, 3, 4 (wrapped)
pushBack 5 -> grow to 8, unrolled: [1] [2] [3] [4] [5] [ ] [ ] [ ], head = 0
```

| Operation | Time |
|---|---|
| `pushFront`, `pushBack` | O(1) amortized (O(n) on the rare resize) |
| `popFront`, `popBack`, `peekFront`, `peekBack`, `get` | O(1) |
| `size`, `isEmpty`, `capacity` | O(1) |
| `toList` | O(n) |

| Method | Returns | Errors |
|---|---|---|
| `pushFront(x)`, `pushBack(x)` | `undefined` | |
| `popFront()`, `popBack()`, `peekFront()`, `peekBack()` | value | `EmptyCollectionError` when empty |
| `get(i)` | i-th value from the front | `RangeError` unless `0 <= i < size` |
| `size()`, `isEmpty()`, `capacity()`, `toList()` | | |

```js
import { Deque } from './deque.js';

const d = new Deque();
d.pushBack(2);
d.pushFront(1);
d.pushBack(3);
d.toList();     // [1, 2, 3]
d.popBack();    // 3
d.get(1);       // 2
```

When not to use it: if you only ever use one end, a `Queue` or `Stack` says more about
your intent. Prefer it over a doubly linked list when you want O(1) indexing and
cache-friendly memory; prefer the linked list when you must splice in the middle.

### Common mistakes (deque)
- `head = (head - 1) % cap` without the floored modulo: head becomes -1.
- Growing by copying the raw buffer instead of unrolling it in logical order.
- `popBack` reading `buf[count - 1]` (forgetting `head`) or `buf[head + count]` (off by one, no wrap).

## How to run
`queue.js` ends with a small `main()` demo that prints each step. It runs only when the file
is executed directly; importing it (as the tests and `index.js` do) prints nothing. The same
demo also exercises `Deque`.

```bash
cd dsa/nodejs
node datastructures/queue/queue.js
```

## Related lessons
- [`../stack`](../stack/README.md): one-ended, LIFO.
- [`../linkedlist`](../linkedlist/README.md): the doubly linked list is the pointer-based deque.
- [`../array`](../array/README.md): the same doubling growth.
- Regression bugs: `tests/regression/datastructures-known-bugs.test.js` (queue) and
  `tests/regression/datastructures-queue-bugs.test.js` (deque).
