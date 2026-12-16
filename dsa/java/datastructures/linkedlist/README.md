# Singly linked list (`SinglyLinkedList<T>`)

A chain of nodes, each holding a value and a pointer to the next node. This version keeps a
`head` (first node) **and** a `tail` (last node) pointer.

## When to use it
- Many insertions/removals at the front, or splicing in the middle when you already hold the node.
- A building block for stacks, queues and hash-table buckets.
- Avoid it when you need random access by index (O(n)) or tight memory (one pointer per node,
  poor cache locality). In everyday Java, `ArrayList` or `ArrayDeque` is usually faster.

## Complexity
| Operation | Time |
|---|---|
| `pushFront`, `pushBack`, `popFront`, `peekFront`, `size` | O(1) |
| `popBack` | O(n): needs the node *before* the tail |
| `find`, `remove(x)`, `reverse`, `toList` | O(n) |
| Space | O(n) |

## API
| Method | Behaviour |
|---|---|
| `pushFront(x)`, `pushBack(x)` | add at either end |
| `popFront()`, `popBack()`, `peekFront()` | `NoSuchElementException` when empty |
| `find(x)` | index of first match or `-1` |
| `remove(x)` | removes the first match, returns `true`/`false` |
| `reverse()` | in place, by flipping `next` pointers (no new nodes) |
| `size()`, `isEmpty()`, `toList()` | |

## Usage
```java
SinglyLinkedList<Integer> list = new SinglyLinkedList<>();
list.pushBack(2);
list.pushFront(1);
list.pushBack(3);   // [1, 2, 3]
list.reverse();     // [3, 2, 1]
list.remove(2);     // true -> [3, 1]
```

## Reversal in three pointers
```
prev = null, cur = head
while cur != null:  next = cur.next; cur.next = prev; prev = cur; cur = next
head = prev   (and tail = the old head)
```

## Common mistakes
- Forgetting to reset `tail` to `null` when the list becomes empty, or to move `tail` back when
  the last node is removed. The next `pushBack` then links onto a detached node.
- Losing the rest of the list in `reverse` by overwriting `cur.next` before saving it.
- Forgetting to update `tail` after `reverse`.
