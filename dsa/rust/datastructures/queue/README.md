# Queue on a circular buffer (Rust)

`Queue<T>` in [`mod.rs`](mod.rs): first in, first out (FIFO), stored in a ring buffer.

## Concept

A naive array queue that dequeues from index 0 shifts every element each time (O(n)). A
**circular buffer** keeps a `head` index and a `len`; the element at queue position `k` lives in
slot `(head + k) % capacity`. Dequeue just advances `head`, wrapping to 0 at the end.

When the buffer is full it doubles (starting at 4). The contents may be wrapped (front near the
end of the buffer, back at the start), so growing **unrolls** them: it copies them out in queue
order into slots `0..len` of the new buffer and resets `head` to 0.

## When to use it

Breadth-first search (`algorithms/graphtraversal/bfs` and Kahn's topological sort run on this queue), task and message queues,
buffering between a producer and a consumer, sliding windows. In real Rust code use
`std::collections::VecDeque`, which is the same idea.

## Complexity

| Operation | Time |
|---|---|
| `enqueue` | O(1) amortised (O(n) on the call that grows) |
| `dequeue`, `peek`, `len`, `is_empty` | O(1) |

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `enqueue(x)` | `enqueue(x)` | `()` |
| `dequeue()` | `dequeue()` | `Result<T, DsaError>` (`Empty`) |
| `peek()` | `peek()` | `Result<&T, DsaError>` |
| `size()` | `len()` | `usize` |
| `is_empty()` | `is_empty()` | `bool` |

Also `new()` and `capacity()`.

## Usage

```rust
use dsa::datastructures::queue::Queue;

let mut q = Queue::new();
for x in 1..=3 {
    q.enqueue(x);
}
assert_eq!(q.dequeue()?, 1);
assert_eq!(q.peek()?, &2);
assert_eq!(q.len(), 2);
```

## Common mistakes

* Growing by copying slots `0..capacity` verbatim: when the buffer is wrapped this puts the
  back of the queue in front of the head (guarded by `queue_wrap_then_grow_keeps_fifo_order`).
* Computing the back slot as `head + len` without `% capacity`.
* Telling "full" from "empty" by `head == tail` alone; keeping an explicit `len` avoids it.
