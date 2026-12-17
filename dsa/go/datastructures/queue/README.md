# Queue and deque on a circular buffer (Go)

Package `tutorials/dsa/datastructures/queue`, two types in two files:

| Type | File | Ends |
|---|---|---|
| `Queue[T]` (this first part) | `queue.go` | add at the back, remove at the front |
| [`Deque[T]`](#deque-double-ended-queue) | `deque.go` | add and remove at both ends |

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/queue/demo
```

# Queue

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

# Deque (double-ended queue)

File `deque.go`, type `Deque[T]`.

## What it is

A deque ("deck") supports push and pop at BOTH ends in O(1), plus O(1)
access by index. It uses the same circular buffer as `Queue`: element `i`
(0 = front) lives at `buf[(head + i) % cap]`. `PushFront` moves `head` one
slot back, wrapping from 0 to `cap - 1`.

```
PushBack 3, PushBack 4, PushFront 2, PushFront 1   (capacity 4)
buf: [ 3 | 4 | 1 | 2 ]   head = 2   order: 1 2 3 4
```

## How it works

* **PushFront**: `head = (head - 1 + cap) % cap`, store, `count++`. The
  `+ cap` makes the modulo floored: Go's `%` keeps the sign, so `(0 - 1) % 4`
  is `-1`, not `3`.
* **PushBack**: store at `(head + count) % cap`, `count++`.
* **PopFront**: read `buf[head]`, zero the slot, `head = (head + 1) % cap`.
* **PopBack**: read `buf[(head + count - 1) % cap]` (NOT `buf[count - 1]`,
  which is only right while `head == 0`), zero the slot.
* **Grow**: when a push finds the buffer full, the capacity doubles (it
  starts at 4 and never shrinks) and the elements are copied in logical order
  into slots `0..count-1`, so `head` becomes 0.

## Complexity

| Operation | Time |
|---|---|
| `PushFront`, `PushBack` | amortised O(1); O(n) when the buffer doubles |
| `PopFront`, `PopBack`, `PeekFront`, `PeekBack`, `Get` | O(1) |
| `Size`, `IsEmpty`, `Capacity` | O(1) |
| `ToSlice` | O(n) |

## When to use it

* Sliding-window maximum/minimum (a monotonic deque), 0-1 BFS, work
  stealing, undo buffers with a size limit, palindrome checks.
* Use it as a stack and a queue at the same time.
* A doubly linked list also gives O(1) at both ends, but without O(1)
  indexing and with one allocation per element.

## API

```go
var ErrEmpty, ErrIndexOutOfRange
func NewDeque[T any]() *Deque[T]  // capacity InitialCapacity (4)
(d) PushFront(x T), PushBack(x T)
(d) PopFront(), PopBack(), PeekFront(), PeekBack() (T, error) // ErrEmpty
(d) Get(i int) (T, error)          // i-th from the front
(d) Size() int
(d) IsEmpty() bool
(d) Capacity() int
(d) ToSlice() []T                  // front to back, never nil
```

## Usage

```go
d := queue.NewDeque[int]()
d.PushBack(2)
d.PushFront(1)
d.PushBack(3)
back, _ := d.PopBack()
fmt.Println(d.ToSlice(), back) // [1 2] 3
```

## Common mistakes

* **Truncating modulo in `PushFront`**: `head` becomes -1 and the program
  panics with an index out of range.
* **Copying the raw buffer when growing a wrapped deque**: the elements come
  out scrambled; copy them in logical order.
* **Indexing the back as `count - 1`** instead of `(head + count - 1) % cap`.

# Related lessons

* `datastructures/stack`: LIFO only.
* `datastructures/linkedlist`: the doubly linked list, a pointer-based deque.
* `algorithms/graphtraversal/bfs`: uses `Queue`.
* `algorithms/slidingwindow`: monotonic deques.
