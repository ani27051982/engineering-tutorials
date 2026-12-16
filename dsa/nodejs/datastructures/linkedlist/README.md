# Singly linked list (`LinkedList`)

A chain of nodes, each holding a value and a `next` pointer. We keep both a
`head` and a `tail` pointer so that adding at either end is O(1).

File: [`linked-list.js`](linked-list.js)

## When to use it
- Many insertions/removals at the front, or splicing nodes you already hold.
- As the building block for stacks, queues, adjacency lists and LRU caches.
- Avoid it for random access: `get(i)` would be O(n), and nodes are scattered in memory.

## Complexity

| Operation | Time |
|---|---|
| `pushFront`, `pushBack`, `popFront`, `peekFront`, `size` | O(1) |
| `popBack` | O(n): singly linked nodes do not know their predecessor |
| `find`, `remove`, `reverse`, `toList` | O(n) |
| Space | O(n) |

## API

| Method | Returns | Errors |
|---|---|---|
| `pushFront(x)`, `pushBack(x)` | `undefined` | |
| `popFront()`, `popBack()`, `peekFront()` | value | `EmptyCollectionError` when empty |
| `find(x)` | index of first match or `-1` | |
| `remove(x)` | `true` if the first match was removed | |
| `reverse()` | `undefined` (in place, pointer reversal, O(1) extra space) | |
| `size()`, `toList()` | number, plain array | |
| `LinkedList.from(iterable)` | new list | |

## Usage

```js
import { LinkedList } from './linked-list.js';

const list = LinkedList.from([5, 7, 5, 9]);
list.find(9);      // 3
list.remove(5);    // true -> [7, 5, 9]
list.reverse();    // [9, 5, 7]
list.popBack();    // 7
```

## Common mistakes
- **Stale tail.** Every operation that can remove the last node (`popBack`, `remove`,
  popping the only node, `reverse`) must update `tail`. Otherwise the next `pushBack`
  attaches to a detached node and the value vanishes (see `tests/regression/datastructures-known-bugs.test.js`).
- Losing the rest of the list in `reverse` by overwriting `current.next` before saving it.
- Forgetting the empty and one-element cases, where head and tail are the same node.
