# Linked lists (`LinkedList`, `DoublyLinkedList`, `CircularLinkedList`)

A linked list is a chain of nodes, each holding a value and a pointer to the
next node. This topic has three variants, one file each:

| File | Class | Links | Ends kept |
|---|---|---|---|
| [`linked-list.js`](linked-list.js) | `LinkedList` (singly) | `next` | `head`, `tail` |
| [`doubly-linked-list.js`](doubly-linked-list.js) | `DoublyLinkedList` | `next` and `prev` | `head`, `tail` |
| [`circular-linked-list.js`](circular-linked-list.js) | `CircularLinkedList` | `next`, last node points back to the first | `tail` only |

## Singly linked list (`LinkedList`)

A chain of nodes, each holding a value and a `next` pointer. We keep both a
`head` and a `tail` pointer so that adding at either end is O(1).

### When to use it
- Many insertions/removals at the front, or splicing nodes you already hold.
- As the building block for stacks, queues, adjacency lists and LRU caches.
- Avoid it for random access: `get(i)` would be O(n), and nodes are scattered in memory.

### Complexity

| Operation | Time |
|---|---|
| `pushFront`, `pushBack`, `popFront`, `peekFront`, `size` | O(1) |
| `popBack` | O(n): singly linked nodes do not know their predecessor |
| `find`, `remove`, `reverse`, `toList` | O(n) |
| Space | O(n) |

### API

| Method | Returns | Errors |
|---|---|---|
| `pushFront(x)`, `pushBack(x)` | `undefined` | |
| `popFront()`, `popBack()`, `peekFront()` | value | `EmptyCollectionError` when empty |
| `find(x)` | index of first match or `-1` | |
| `remove(x)` | `true` if the first match was removed | |
| `reverse()` | `undefined` (in place, pointer reversal, O(1) extra space) | |
| `size()`, `toList()` | number, plain array | |
| `LinkedList.from(iterable)` | new list | |

### Usage

```js
import { LinkedList } from './linked-list.js';

const list = LinkedList.from([5, 7, 5, 9]);
list.find(9);      // 3
list.remove(5);    // true -> [7, 5, 9]
list.reverse();    // [9, 5, 7]
list.popBack();    // 7
```

### Common mistakes (singly)
- **Stale tail.** Every operation that can remove the last node (`popBack`, `remove`,
  popping the only node, `reverse`) must update `tail`. Otherwise the next `pushBack`
  attaches to a detached node and the value vanishes (see `tests/regression/datastructures-known-bugs.test.js`).
- Losing the rest of the list in `reverse` by overwriting `current.next` before saving it.
- Forgetting the empty and one-element cases, where head and tail are the same node.

## Doubly linked list (`DoublyLinkedList`)

Every node also knows its predecessor (`prev`). That makes BOTH ends O(1),
including `popBack`, lets an index walk start from the nearer end, and lets a
node you already hold be unlinked in O(1) (the basis of an LRU cache).

```
null <- [1] <-> [2] <-> [3] -> null
        head            tail
```

How it works:
1. **Push** at an end: link the new node to the old end in both directions, move `head`/`tail`.
2. **Unlink** a node: `prev.next = next` (or `head = next`), `next.prev = prev` (or `tail = prev`).
   Popping the only node therefore clears both `head` and `tail`.
3. **insert(i, x)** in the middle: find the node `after` at index i, then fix FOUR links:
   `node.prev = before`, `node.next = after`, `before.next = node`, `after.prev = node`.
4. **get/insert/removeAt** walk from the head if `i < size / 2`, otherwise from the tail.
5. **reverse**: swap `prev` and `next` in every node, then swap `head` and `tail`.
6. `toListReverse()` walks only the `prev` links, so a missing back link is visible.

Invariants: `head.prev` and `tail.next` are null; `n.next.prev === n` for every node.

| Operation | Time |
|---|---|
| `pushFront`, `pushBack`, `popFront`, `popBack`, `peekFront`, `peekBack`, `size` | O(1) |
| `get`, `insert`, `removeAt` | O(min(i, n - i)) |
| `find`, `remove`, `reverse`, `toList`, `toListReverse` | O(n) |

| Method | Returns | Errors |
|---|---|---|
| `pushFront(x)`, `pushBack(x)` | `undefined` | |
| `popFront()`, `popBack()`, `peekFront()`, `peekBack()` | value | `EmptyCollectionError` when empty |
| `get(i)`, `removeAt(i)` | value | `RangeError` unless `0 <= i < size` |
| `insert(i, x)` | `undefined` (`i === size` appends) | `RangeError` unless `0 <= i <= size` |
| `find(x)`, `remove(x)` | index or -1; `true` if the first match was removed | |
| `reverse()`, `size()`, `toList()`, `toListReverse()` | | |

```js
import { DoublyLinkedList } from './doubly-linked-list.js';

const list = DoublyLinkedList.from([1, 2, 4]);
list.insert(2, 3);        // [1, 2, 3, 4]
list.popBack();           // 4, O(1)
list.toListReverse();     // [3, 2, 1]
list.reverse();           // [3, 2, 1]
```

Common mistakes: forgetting `after.prev = node` on a middle insert (the forward walk looks
fine, the backward walk skips the node); popping the last node without clearing BOTH ends;
reversing the links but not swapping `head` and `tail`.

## Circular linked list (`CircularLinkedList`)

The last node points back to the first, so the nodes form a ring. Only `tail`
is stored: `tail.next` IS the head, so both ends are one step away.

```
 head = tail.next          tail
       v                    v
     [1] ----> [2] ----> [3]
      ^                    |
      +--------------------+
```

How it works:
1. **pushFront(x)**: an empty list gets one node pointing to itself; otherwise splice the
   node between `tail` and `tail.next`.
2. **pushBack(x)**: `pushFront(x)`, then advance `tail` one step: the new node becomes the tail.
3. **popFront()**: unlink `tail.next`; if it was the only node, `tail = null`.
4. **rotate(k)**: advance `tail` `k mod size` steps; no node is relinked
   (`[1,2,3,4,5]` rotate 2 → `[3,4,5,1,2]`).
5. **cycle(m)**: the first `m` values walking round the ring (`[1,2,3]`, 7 → `[1,2,3,1,2,3,1]`).
6. **josephus(k)**: counting starts at the head (which counts as 1); every k-th node is
   removed and counting restarts after it. Values 1..7, k = 3 → `[3, 6, 2, 7, 5, 1, 4]`.
   Keeping a pointer to the node BEFORE the counted one makes each removal O(1).

| Operation | Time |
|---|---|
| `pushFront`, `pushBack`, `popFront`, `peekFront`, `peekBack`, `size` | O(1) |
| `rotate(k)` | O(k mod n) |
| `cycle(m)` | O(m) |
| `find`, `remove`, `toList` | O(n) |
| `josephus(k)` | O(n · k) |

| Method | Returns | Errors |
|---|---|---|
| `pushFront(x)`, `pushBack(x)` | `undefined` | |
| `popFront()`, `peekFront()`, `peekBack()` | value | `EmptyCollectionError` when empty |
| `rotate(k)` | `undefined` (no-op when empty) | `RangeError` if `k < 0` |
| `cycle(m)` | list (`[]` when empty) | `RangeError` if `m < 0` |
| `find(x)`, `remove(x)` | index from the head or -1; boolean | |
| `josephus(k)` | elimination order; the list is empty afterwards | `RangeError` if `k < 1` |
| `size()`, `toList()` | | |

```js
import { CircularLinkedList } from './circular-linked-list.js';

const ring = CircularLinkedList.from([1, 2, 3, 4, 5]);
ring.rotate(13);          // 13 mod 5 = 3 steps: [4, 5, 1, 2, 3]
ring.cycle(7);            // [4, 5, 1, 2, 3, 4, 5]
CircularLinkedList.from([1, 2, 3, 4, 5, 6, 7]).josephus(3); // [3, 6, 2, 7, 5, 1, 4]
```

When to use it: round-robin scheduling, playlists on repeat, buffers that wrap, and the
Josephus problem. Common mistakes: removing the tail without making its predecessor the new
tail; a single node whose `next` is null instead of itself; rotating by `k` steps instead of
`k mod size`; a loop that never ends because it waits for `null` in a ring.

## How to run
`linked-list.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.
The same demo also exercises `DoublyLinkedList` and `CircularLinkedList`.

```bash
cd dsa/nodejs
node datastructures/linkedlist/linked-list.js
```

## Related lessons
- [`../array`](../array/README.md): contiguous storage, O(1) random access.
- [`../queue`](../queue/README.md): the deque gives O(1) at both ends on an array.
- [`../hashtable`](../hashtable/README.md): separate chaining keeps a list per bucket.
- Regression bugs: `tests/regression/datastructures-known-bugs.test.js` (singly) and
  `tests/regression/datastructures-linkedlist-bugs.test.js` (doubly, circular).
