# Queue as a circular buffer (Go)

Package `tutorials/dsa/datastructures/queue`, file `queue.go`.

## What it is

A first-in, first-out (FIFO) queue: values leave in the order they arrived.
It is stored as a **circular buffer**: a fixed-size slice, the index of the
front element (`head`) and the number of elements (`count`). The back of the
queue is at `(head + count) % len(buf)`, so writes wrap around to the start
and reuse slots freed by `Dequeue`.

```
buf:   [ 5 | 6 | _ | 3 | 4 ]      head = 3, count = 4
                     ^front       order: 3 4 5 6
```

When the buffer is full it doubles and **unrolls** the contents, so the
front lands at index 0 of the new buffer:

```
old: [ 5 | 6 | 3 | 4 ]  head = 2
new: [ 3 | 4 | 5 | 6 | _ | _ | _ | _ ]  head = 0
```

## When to use it

* Breadth-first search (`algorithms/graphtraversal/bfs` and Kahn's topological sort in `algorithms/graphordering/topologicalsortkahn` use this queue).
* Task queues, buffering between a producer and a consumer, rate limiters.
* In Go, a buffered channel is a concurrency-safe queue; this type is the
  single-goroutine data structure behind the idea.

## Complexity

| Operation | Time |
|---|---|
| `Enqueue` | amortised O(1); O(n) when it doubles |
| `Dequeue`, `Peek`, `Size`, `IsEmpty` | O(1) |

## API

```go
func New[T any]() *Queue[T]            // capacity InitialCapacity (4)
func (q *Queue[T]) Enqueue(x T)
func (q *Queue[T]) Dequeue() (T, error) // ErrEmpty on an empty queue
func (q *Queue[T]) Peek() (T, error)
func (q *Queue[T]) Size() int
func (q *Queue[T]) IsEmpty() bool

var ErrEmpty
```

## Usage

```go
q := queue.New[string]()
q.Enqueue("ana")
q.Enqueue("bo")
first, _ := q.Dequeue()
fmt.Println(first, q.Size()) // ana 1
```

## Common mistakes

* **Copying the buffer as-is when growing.** If the contents wrap, the part
  at the start of the old buffer belongs *after* the part at the end; a
  straight `copy(bigger, buf)` scrambles the order. This exact bug is covered
  by the fixture case "wrap around then grow" and a named regression test.
* **Using `items = items[1:]` as a queue.** It works, but the backing array
  never reuses the freed front slots.
* **Tracking `head` and `tail` without a count.** Then "full" and "empty"
  look identical (`head == tail`); keeping `count` removes the ambiguity.
