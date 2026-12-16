# Singly linked list (Go)

Package `tutorials/dsa/datastructures/linkedlist`, file `linked_list.go`.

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
