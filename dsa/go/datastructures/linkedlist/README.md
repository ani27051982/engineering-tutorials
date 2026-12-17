# Linked lists: singly, doubly and circular (Go)

Package `tutorials/dsa/datastructures/linkedlist`, three variants in three
files:

| Variant | File | Type |
|---|---|---|
| singly linked list (this first part) | `linked_list.go` | `LinkedList[T]` |
| [doubly linked list](#doubly-linked-list) | `doubly_linked_list.go` | `DoublyLinkedList[T]` |
| [circular linked list](#circular-linked-list) | `circular_linked_list.go` | `CircularLinkedList[T]` |

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./datastructures/linkedlist/demo
```

# Singly linked list

## What it is

A chain of nodes where each node holds a value and a pointer to the next
node. This version keeps a pointer to the first node (`head`) **and** the last
node (`tail`), plus a size counter.

```
head                      tail
 |                         |
[1] -> [2] -> [3] -> [4] -> nil
```

## When to use it

* Many insertions or removals at the front (O(1), no shifting).
* As the building block for queues, adjacency lists or LRU caches.
* Avoid it for index-based access (O(n)) and tight loops over the data:
  nodes are scattered in memory, which is slow for the CPU cache. In Go, a
  slice is usually the better default; the standard library's
  `container/list` is a doubly linked list if you really need one.

## Complexity

| Operation | Time | Why |
|---|---|---|
| `PushFront`, `PushBack`, `PopFront`, `PeekFront`, `Size` | O(1) | head, tail and size are stored |
| `PopBack` | O(n) | the node before the tail is only reachable from the head |
| `Find`, `Remove(x)`, `Reverse`, `ToSlice` | O(n) | |

`Reverse` uses O(1) extra space: it flips the `next` pointers in place.

## API

```go
func New[T comparable]() *LinkedList[T]   // the zero value also works
func (l *LinkedList[T]) PushFront(x T)
func (l *LinkedList[T]) PushBack(x T)
func (l *LinkedList[T]) PopFront() (T, error)
func (l *LinkedList[T]) PopBack() (T, error)
func (l *LinkedList[T]) PeekFront() (T, error)
func (l *LinkedList[T]) Find(x T) int     // index or -1
func (l *LinkedList[T]) Remove(x T) bool  // first occurrence
func (l *LinkedList[T]) Reverse()
func (l *LinkedList[T]) Size() int
func (l *LinkedList[T]) ToSlice() []T     // never nil

var ErrEmpty
```

## Usage

```go
l := linkedlist.New[string]()
l.PushBack("b")
l.PushBack("c")
l.PushFront("a")
l.Reverse()
fmt.Println(l.ToSlice()) // [c b a]
```

## Common mistakes

* **Stale tail after removing the last node.** When `PopBack`, `PopFront` or
  `Remove` empties the list or removes the tail node, `tail` must move too.
  Otherwise the next `PushBack` links onto a node that is no longer in the
  list and the value disappears (see the regression tests).
* **Losing the rest of the list while reversing.** Save `cur.next` before
  overwriting it.
* **Forgetting to swap head and tail** at the end of `Reverse`.
* **Forgetting to update `size`** on one of the paths, so `Size()` drifts
  away from the real length. The unit tests walk the list after each change
  to check this invariant.

# Doubly linked list

File `doubly_linked_list.go`, type `DoublyLinkedList[T]`.

## What it is

Every node points to its successor (`next`) AND its predecessor (`prev`);
the list keeps `head`, `tail` and a size counter.

```
nil <- [1] <-> [2] <-> [3] -> nil
       head            tail
```

The extra pointer per node buys O(1) removal of any node you hold (no walk
to find its predecessor), O(1) `PopBack`, and walking in both directions.
Invariants: `head.prev == nil`, `tail.next == nil`, `n.next.prev == n` for
every node, and head and tail are both nil exactly when the list is empty.

## How it works

* **Unlink a node** (used by every removal): `prev.next = next` (or move
  `head`), `next.prev = prev` (or move `tail`). Removing the only node sets
  BOTH head and tail to nil.
* **Insert(i, x)** in the middle: find the node currently at `i` (`after`),
  then link four pointers: `node.prev = after.prev`, `node.next = after`,
  `after.prev.next = node`, `after.prev = node`. `i == Size()` appends.
* **Index access** walks from the nearer end: at most n/2 steps.
* **Reverse**: swap `prev` and `next` in every node, then swap head and
  tail; nothing is allocated.

## Complexity

| Operation | Time |
|---|---|
| `PushFront`, `PushBack`, `PopFront`, `PopBack`, `PeekFront`, `PeekBack`, `Size` | O(1) |
| `Get`, `Insert`, `RemoveAt` | O(min(i, n-i)) |
| `Find`, `Remove(x)`, `Reverse`, `ToSlice`, `ToSliceReverse` | O(n) |

## When to use it

* Deques with O(1) work at both ends, LRU caches (a map to nodes plus a
  doubly linked recency list: move-to-front is an unlink and a push),
  browser history, undo/redo, text editor buffers.
* Go's `container/list` is a doubly linked list. As with the singly list,
  prefer a slice (or the circular-buffer deque in `datastructures/queue`)
  unless you need O(1) removal of nodes in the middle.

## API

```go
var ErrEmpty, ErrIndexOutOfRange
func NewDoubly[T comparable]() *DoublyLinkedList[T] // the zero value also works
(l) PushFront(x T), PushBack(x T)
(l) PopFront(), PopBack(), PeekFront(), PeekBack() (T, error) // ErrEmpty
(l) Get(i int) (T, error)          // ErrIndexOutOfRange; no negative indices
(l) Insert(i int, x T) error       // 0 <= i <= Size()
(l) RemoveAt(i int) (T, error)
(l) Find(x T) int                  // first index or -1
(l) Remove(x T) bool               // first occurrence
(l) Reverse()
(l) Size() int
(l) ToSlice(), ToSliceReverse() []T // head->tail, tail->head via prev links
```

## Usage

```go
l := linkedlist.NewDoubly[string]()
l.PushBack("a")
l.PushBack("c")
_ = l.Insert(1, "b")
fmt.Println(l.ToSlice(), l.ToSliceReverse()) // [a b c] [c b a]
```

## Common mistakes

* **Clearing only one end when the last node goes**: `ToSliceReverse`
  still shows the removed value.
* **Forgetting `after.prev = node`** on a middle insert: the forward walk
  looks right, the backward walk skips the new node. Comparing `ToSlice` with
  the reverse of `ToSliceReverse` catches every broken back link.
* **Reversing the links but not swapping head and tail.**
* **Accepting negative indices** as "from the end": they are errors here.

# Circular linked list

File `circular_linked_list.go`, type `CircularLinkedList[T]`.

## What it is

A singly linked list whose last node points back to the first, so the nodes
form a ring. It keeps ONLY a `tail` pointer: `tail.next` is the head, so both
ends are reachable in O(1) from one pointer. A single node points to itself;
the list is empty exactly when `tail == nil`.

```
     +-> [1] -> [2] -> [3] -+
     |                ^tail |
     +----------------------+
```

## How it works

* **PushFront**: insert the new node between `tail` and `tail.next`.
  **PushBack** is the same insertion followed by `tail = tail.next`: in a
  ring, "before the head" and "after the tail" are the same place.
* **Removal** always unlinks "the node after `prev`" (the only node whose
  predecessor a singly linked ring knows). If the victim was the tail, `prev`
  becomes the tail; if it was the last node, `tail = nil`.
* **Rotate(k)** moves the head forward by advancing `tail` k mod n times:
  `[1 2 3 4 5]` rotated by 2 is `[3 4 5 1 2]`.
* **Cycle(n)** walks n steps from the head, wrapping round.
* **Josephus(k)**: keep a pointer to the node before the next candidate,
  step k-1 times, remove the node after it, repeat until empty. Counting
  starts at the head (which counts as 1) and restarts after the removed node:
  1..7 with k = 3 eliminates `[3 6 2 7 5 1 4]`.
* Loops count steps (`for i := 0; i < size; i++`) because a ring has no nil
  to stop at.

## Complexity

| Operation | Time |
|---|---|
| `PushFront`, `PushBack`, `PopFront`, `PeekFront`, `PeekBack`, `Size` | O(1) |
| `Rotate(k)` | O(k mod n) |
| `Cycle(n)` | O(n) |
| `Find`, `Remove`, `ToSlice` | O(n) |
| `Josephus(k)` | O(n k) |

## When to use it

* Round-robin scheduling (rotate by one to give the next process a turn),
  multiplayer turn order, circular buffers of nodes, the Josephus problem.
* For a fixed-capacity FIFO, a circular *array* (`datastructures/queue`) is
  more compact and cache-friendly.

## API

```go
var ErrEmpty, ErrInvalidArgument
func NewCircular[T comparable]() *CircularLinkedList[T] // the zero value also works
(l) PushFront(x T), PushBack(x T)
(l) PopFront(), PeekFront(), PeekBack() (T, error) // ErrEmpty
(l) Rotate(k int) error            // k >= 0, uses k mod size
(l) Cycle(n int) ([]T, error)      // n >= 0, wraps round
(l) Find(x T) int
(l) Remove(x T) bool
(l) Josephus(k int) ([]T, error)   // k >= 1; empties the list
(l) Size() int
(l) ToSlice() []T                  // once round, from the head
```

## Usage

```go
l := linkedlist.NewCircular[int]()
for v := 1; v <= 7; v++ {
    l.PushBack(v)
}
order, _ := l.Josephus(3)
fmt.Println(order) // [3 6 2 7 5 1 4]
```

## Common mistakes

* **Removing the tail without moving `tail` back**: `PeekBack` and
  `PushBack` then use a node that is no longer in the ring.
* **A single node that does not point to itself**, or popping it without
  setting `tail = nil`.
* **Looping until nil**: there is none; count steps instead.
* **Rotating k times instead of k mod n**: `Rotate(1 << 50)` would never
  finish.

# Related lessons

* `datastructures/queue`: the circular-buffer queue and deque (array-based
  alternatives to linked lists at the ends).
* `datastructures/array`: random access in O(1).
* `datastructures/hashtable`: chaining keeps a list per bucket.
