# Queue and deque on a circular buffer (Rust)

`Queue<T>` in [`mod.rs`](mod.rs): first in, first out (FIFO), stored in a ring buffer.
`Deque<T>` in [`deque.rs`](deque.rs): the double-ended version, described in its own section below.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `queue`.

```bash
cd dsa/rust
cargo run --example queue    # or: make run EXAMPLE=queue
```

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

## Deque (double-ended queue)

`Deque<T>` in [`deque.rs`](deque.rs): push and pop at **both** ends in O(1), on the same kind of
ring buffer.

### How it works

Element `i` (0 = front) lives in slot `(head + i) mod capacity`.

1. `push_back(x)` writes slot `(head + len) mod capacity`.
2. `push_front(x)` first moves `head` one slot back, `head = (head − 1) mod capacity`, using a
   **floored** modulo so slot 0 wraps to the last slot. With `usize` this is written
   `(head + capacity − 1) % capacity`.
3. `pop_front()` reads slot `head` and advances it; `pop_back()` reads slot
   `(head + len − 1) mod capacity`.
4. A push that finds the buffer full doubles it (starting at 4, never shrinking), copying the
   elements **in deque order** into slots `0..len` and resetting `head` to 0.

| Operation | Time |
|---|---|
| `push_front`, `push_back` | O(1) amortised (O(n) on the call that grows) |
| `pop_*`, `peek_*`, `get`, `len`, `is_empty`, `capacity` | O(1) |
| `to_vec` | O(n) |

| Fixture name | Rust | Returns |
|---|---|---|
| `push_front(x)` / `push_back(x)` | same | `()` |
| `pop_front()` / `pop_back()` / `peek_front()` / `peek_back()` | same | `Result<T or &T, DsaError>` (`Empty`) |
| `get(i)` | `get(i: usize)` | `Result<&T, DsaError>` (`IndexOutOfBounds`) |
| `size()` / `is_empty()` / `capacity()` / `to_list()` | `len()` / same / same / `to_vec()` | |

```rust
use dsa::datastructures::queue::deque::Deque;

let mut d = Deque::new();
d.push_back(2);
d.push_front(1);
d.push_back(3);
assert_eq!(d.pop_back()?, 3);  // stack end
assert_eq!(d.pop_front()?, 1); // queue end
```

**Use it** for sliding-window maximum/minimum, 0-1 BFS, undo histories with a size limit, and
whenever you need both a stack and a queue. In real code use `std::collections::VecDeque`, which is
this exact design.

**Common mistakes**: computing `head − 1` with a truncating `%` (−1 in C, Java, Go, JavaScript; a
`usize` underflow panic in Rust) (`deque_push_front_wraps_below_zero`); growing by copying the raw
buffer (`deque_grow_while_wrapped_keeps_order`); reading the back at `len − 1` instead of
`head + len − 1` (`deque_pop_back_index_uses_head_plus_size_minus_one`).

## Related lessons

[Stack](../stack/README.md), [doubly linked list](../linkedlist/README.md) (the pointer-based way to
get O(1) at both ends), [heap / priority queue](../heap/README.md) (a queue ordered by priority),
[BFS](../../algorithms/graphtraversal/bfs/README.md) (runs on the FIFO queue).

