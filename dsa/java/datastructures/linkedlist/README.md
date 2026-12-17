# Linked lists (`SinglyLinkedList<T>`, `DoublyLinkedList<T>`, `CircularLinkedList<T>`)

Three variants live in this folder, each its own class:

| Class | Links | Ends kept | Highlights |
|---|---|---|---|
| [`SinglyLinkedList<T>`](#singly-linked-list-singlylinkedlistt) | `next` | head, tail | in-place reverse; `popBack` is O(n) |
| [`DoublyLinkedList<T>`](#doubly-linked-list-doublylinkedlistt) | `next` + `prev` | head, tail | O(1) at both ends, index walk from the nearer end |
| [`CircularLinkedList<T>`](#circular-linked-list-circularlinkedlistt) | `next`, last node points to the first | tail only | `rotate`, `cycle`, Josephus |

## Singly linked list (`SinglyLinkedList<T>`)

A chain of nodes, each holding a value and a pointer to the next node. This version keeps a
`head` (first node) **and** a `tail` (last node) pointer.

### When to use it
- Many insertions/removals at the front, or splicing in the middle when you already hold the node.
- A building block for stacks, queues and hash-table buckets.
- Avoid it when you need random access by index (O(n)) or tight memory (one pointer per node,
  poor cache locality). In everyday Java, `ArrayList` or `ArrayDeque` is usually faster.

### Complexity
| Operation | Time |
|---|---|
| `pushFront`, `pushBack`, `popFront`, `peekFront`, `size` | O(1) |
| `popBack` | O(n): needs the node *before* the tail |
| `find`, `remove(x)`, `reverse`, `toList` | O(n) |
| Space | O(n) |

### API
| Method | Behaviour |
|---|---|
| `pushFront(x)`, `pushBack(x)` | add at either end |
| `popFront()`, `popBack()`, `peekFront()` | `NoSuchElementException` when empty |
| `find(x)` | index of first match or `-1` |
| `remove(x)` | removes the first match, returns `true`/`false` |
| `reverse()` | in place, by flipping `next` pointers (no new nodes) |
| `size()`, `isEmpty()`, `toList()` | |

### Usage
```java
SinglyLinkedList<Integer> list = new SinglyLinkedList<>();
list.pushBack(2);
list.pushFront(1);
list.pushBack(3);   // [1, 2, 3]
list.reverse();     // [3, 2, 1]
list.remove(2);     // true -> [3, 1]
```

### Reversal in three pointers
```
prev = null, cur = head
while cur != null:  next = cur.next; cur.next = prev; prev = cur; cur = next
head = prev   (and tail = the old head)
```

### Common mistakes
- Forgetting to reset `tail` to `null` when the list becomes empty, or to move `tail` back when
  the last node is removed. The next `pushBack` then links onto a detached node.
- Losing the rest of the list in `reverse` by overwriting `cur.next` before saving it.
- Forgetting to update `tail` after `reverse`.

## Doubly linked list (`DoublyLinkedList<T>`)

Every node also points back to its predecessor. Removing any node you hold is now O(1) (no walk
to find the node before it), so `popBack` is O(1), and index operations walk from whichever end
is nearer.

```
null <- [1] <-> [2] <-> [3] -> null
         ^head           ^tail
```

### How it works
1. `pushFront`/`pushBack`: link the new node to the old end; if the list was empty it becomes
   both head and tail.
2. `unlink(node)` patches each side independently: no predecessor means the node was the head,
   so `head` moves; no successor means it was the tail, so `tail` moves. Removing the only node
   therefore clears **both** ends.
3. `insert(i, x)` in the middle changes four pointers: `node.prev`, `node.next`,
   `before.next` and `after.prev`.
4. `reverse()` swaps `prev` and `next` in every node, then swaps `head` and `tail`.
5. Invariants: `head.prev == null`, `tail.next == null`, `n.next.prev == n` for every node.
   `toListReverse()` walks the `prev` links, so comparing it with `toList()` checks them.

### Complexity
| Operation | Time |
|---|---|
| `pushFront`, `pushBack`, `popFront`, `popBack`, `peekFront`, `peekBack`, `size` | O(1) |
| `get(i)`, `insert(i, x)`, `removeAt(i)` | O(min(i, n − i)) |
| `find`, `remove(x)`, `reverse`, `toList`, `toListReverse` | O(n) |
| Space | O(n), two pointers per node |

### API
| Method | Behaviour |
|---|---|
| `pushFront(x)`, `pushBack(x)` | |
| `popFront()`, `popBack()`, `peekFront()`, `peekBack()` | `NoSuchElementException` when empty |
| `get(i)`, `removeAt(i)` | `IndexOutOfBoundsException` unless `0 ≤ i < size` |
| `insert(i, x)` | `0 ≤ i ≤ size` (`i == size` appends) |
| `find(x)`, `remove(x)` | first occurrence; `-1` / `false` if absent |
| `reverse()`, `size()`, `isEmpty()`, `toList()`, `toListReverse()` | |

### Usage
```java
DoublyLinkedList<Integer> d = new DoublyLinkedList<>();
d.pushBack(1);
d.pushBack(3);
d.insert(1, 2);          // [1, 2, 3]
d.popBack();             // 3, in O(1)
d.toListReverse();       // [2, 1]
```

### When to use it
LRU caches (hash map + doubly linked list), editors' undo lists, `java.util.LinkedList`, any
time you hold a node and must delete it in O(1). The price is one more pointer per node.

### Common mistakes
- Forgetting `after.prev = node` when inserting in the middle (forward walks look fine,
  backward walks skip the node).
- Clearing only one end when the last node is removed.
- Reversing the links without swapping `head` and `tail`.

## Circular linked list (`CircularLinkedList<T>`)

A singly linked list whose last node points back to the first, so the nodes form a ring. Only a
`tail` pointer is stored: the head is `tail.next`, so both ends are one step away.

```
 head = tail.next          tail
   v                         v
  [1] ----> [2] ----> [3] --+
   ^                        |
   +------------------------+
```

### How it works
1. `pushFront(x)`: splice the node between `tail` and the old head (a lone node points to itself).
2. `pushBack(x)`: `pushFront(x)` then `tail = tail.next`: the new node becomes the tail.
3. `rotate(k)`: move `tail` forward `k mod size` steps; the head moves with it, so
   `[1,2,3,4,5]` rotated by 2 is `[3,4,5,1,2]`.
4. `cycle(n)`: walk n steps from the head, wrapping round: `[1,2,3]`, 7 → `[1,2,3,1,2,3,1]`.
5. Removal works on "the node after `prev`". Removing the tail makes its predecessor the new
   tail; removing the only node sets `tail = null`.
6. `josephus(k)`: counting starts at the head (which counts as 1); the k-th node is removed and
   counting restarts at the next node. 1..7 with k = 3 gives `[3, 6, 2, 7, 5, 1, 4]`, and the
   list is empty afterwards.

### Complexity
| Operation | Time |
|---|---|
| `pushFront`, `pushBack`, `popFront`, `peekFront`, `peekBack`, `size` | O(1) |
| `rotate(k)` | O(k mod n) |
| `cycle(n)` | O(n requested) |
| `find`, `remove`, `toList` | O(n) |
| `josephus(k)` | O(n · k) |
| Space | O(n) |

### API
| Method | Behaviour |
|---|---|
| `pushFront(x)`, `pushBack(x)`, `popFront()`, `peekFront()`, `peekBack()` | `NoSuchElementException` when empty |
| `rotate(k)` | `IllegalArgumentException` if `k < 0` (even when empty); no-op on an empty list |
| `cycle(n)` | `IllegalArgumentException` if `n < 0`; `[]` for an empty list |
| `find(x)`, `remove(x)` | first occurrence counting from the head |
| `josephus(k)` | elimination order; `IllegalArgumentException` if `k < 1` |
| `size()`, `isEmpty()`, `toList()` | |

### Usage
```java
CircularLinkedList<String> turns = new CircularLinkedList<>();
for (String p : List.of("ann", "bob", "cy")) turns.pushBack(p);
turns.rotate(1);         // [bob, cy, ann]: next player's turn
turns.cycle(4);          // [bob, cy, ann, bob]
```

### When to use it
Round-robin scheduling, turn order in games, ring buffers of nodes, the Josephus problem:
anything where "after the last comes the first".

### Common mistakes
- Looping `while (n != null)`: a ring has no `null`, so count steps instead.
- Forgetting to move `tail` back when the tail node is removed.
- A single node that does not point to itself; popping it without setting `tail = null`.
- `rotate(k)` without `k mod size`: rotate(1,000,000,000) on 5 elements should take 0 steps.

## How to run
`SinglyLinkedList` has a `main` that demonstrates this lesson (it covers `DoublyLinkedList` and
`CircularLinkedList` too) and prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.linkedlist.SinglyLinkedList
# or, without make:
mvn -q compile && java -cp target/classes datastructures.linkedlist.SinglyLinkedList
```

## Related lessons
[array](../array/README.md), [stack](../stack/README.md), [queue](../queue/README.md) (deque),
[hashtable](../hashtable/README.md) (chains are lists).
