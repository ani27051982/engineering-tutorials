"""Reference implementations for the data-structure part of the DSA expansion.

Why this module exists
----------------------
Six languages implement every data structure in the catalogue and all six
regression suites replay the same JSON fixtures. This module is the single
source of truth for those fixtures: it holds deliberately plain reference
implementations, feeds hand-picked operation scripts through them and hands the
results to ``tools/generate_fixtures.py`` via :func:`extend`.

The contract every implementation must follow is written down in
``spec/datastructures.md``. The short version:

* A data-structure case is ``{"name", ["args"], "ops", "expected"}``. A fresh
  object is built with ``args`` (positional constructor arguments, absent means
  "no arguments"), then every ``[op, *op_args]`` in ``ops`` is applied in order
  and ``expected[i]`` is the result of ``ops[i]``.
* ``null`` means "returns nothing", ``"error"`` means "must fail".
* Each top-level key of a fixture file maps to a list of cases.
* Function-style fixtures (``string.json``, ``matrix.json`` and
  ``binarytree.json``'s ``from_level_order``) list inputs and ``expected``.

Nothing here depends on Python's own hash functions or dict iteration order:
whenever a structure has no natural order (hash table keys, graph edges,
disjoint-set groups) the operation returns a sorted list.

The reference implementations favour clarity over speed. Where an internal
detail is observable (a growth policy, the root chosen by union by rank, the
shape of a balanced tree) the code follows the rule in the spec exactly and the
comment says why the rule matters.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

ERROR = "error"

# Exceptions that a reference operation raises to mean "this op must fail".
# Anything else (TypeError, AttributeError...) is a bug in the reference and is
# allowed to crash the generator.
_EXPECTED_FAILURES = (IndexError, KeyError, ValueError)


def run_script(factory, ops, args=()):
    """Apply ``[op, *op_args]`` scripts to ``factory(*args)`` and collect results."""
    obj = factory(*args)
    out = []
    for op, *op_args in ops:
        try:
            out.append(getattr(obj, op)(*op_args))
        except _EXPECTED_FAILURES:
            out.append(ERROR)
    return out


def script_case(name, factory, ops, args=None):
    """One operation-script case in the shared fixture shape."""
    case = {"name": name}
    if args is not None:
        case["args"] = list(args)
    case["ops"] = ops
    case["expected"] = run_script(factory, ops, args or ())
    return case


def _check_index(i, upper_exclusive):
    """Indices are plain non-negative integers; Python-style negative indexing is NOT allowed."""
    if not 0 <= i < upper_exclusive:
        raise IndexError(i)


# ==========================================================================
# linkedlist: doubly and circular (the singly list is in generate_fixtures.py)
# ==========================================================================
class _DNode:
    __slots__ = ("value", "prev", "next")

    def __init__(self, value):
        self.value, self.prev, self.next = value, None, None


class RefDoublyLinkedList:
    """Doubly linked list with head and tail.

    Invariants: ``head.prev is None``, ``tail.next is None``, for every node
    ``n.next.prev is n``, and head/tail are both None exactly when empty.
    ``to_list_reverse`` walks the ``prev`` links from the tail, so a broken
    back link shows up in the fixtures even when ``to_list`` looks right.
    """

    def __init__(self):
        self.head = self.tail = None
        self.count = 0

    def _node_at(self, i):
        # Walk from whichever end is closer: the classic doubly-linked payoff.
        if i < self.count // 2:
            node = self.head
            for _ in range(i):
                node = node.next
        else:
            node = self.tail
            for _ in range(self.count - 1 - i):
                node = node.prev
        return node

    def _unlink(self, node):
        if node.prev is None:
            self.head = node.next
        else:
            node.prev.next = node.next
        if node.next is None:
            self.tail = node.prev
        else:
            node.next.prev = node.prev
        self.count -= 1
        return node.value

    def push_front(self, x):
        node = _DNode(x)
        node.next = self.head
        if self.head is None:
            self.tail = node
        else:
            self.head.prev = node
        self.head = node
        self.count += 1

    def push_back(self, x):
        node = _DNode(x)
        node.prev = self.tail
        if self.tail is None:
            self.head = node
        else:
            self.tail.next = node
        self.tail = node
        self.count += 1

    def pop_front(self):
        if self.head is None:
            raise IndexError("empty")
        return self._unlink(self.head)

    def pop_back(self):
        if self.tail is None:
            raise IndexError("empty")
        return self._unlink(self.tail)

    def peek_front(self):
        if self.head is None:
            raise IndexError("empty")
        return self.head.value

    def peek_back(self):
        if self.tail is None:
            raise IndexError("empty")
        return self.tail.value

    def get(self, i):
        _check_index(i, self.count)
        return self._node_at(i).value

    def insert(self, i, x):
        """Insert so that ``x`` ends up at index ``i``; ``i == size`` appends."""
        if not 0 <= i <= self.count:
            raise IndexError(i)
        if i == 0:
            return self.push_front(x)
        if i == self.count:
            return self.push_back(x)
        after = self._node_at(i)
        node = _DNode(x)
        node.prev, node.next = after.prev, after
        after.prev.next = node
        after.prev = node
        self.count += 1

    def remove_at(self, i):
        _check_index(i, self.count)
        return self._unlink(self._node_at(i))

    def find(self, x):
        node, i = self.head, 0
        while node:
            if node.value == x:
                return i
            node, i = node.next, i + 1
        return -1

    def remove(self, x):
        """Remove the FIRST occurrence of ``x``."""
        node = self.head
        while node:
            if node.value == x:
                self._unlink(node)
                return True
            node = node.next
        return False

    def reverse(self):
        node = self.head
        while node:
            node.prev, node.next = node.next, node.prev
            node = node.prev  # the old next
        self.head, self.tail = self.tail, self.head

    def size(self):
        return self.count

    def to_list(self):
        out, node = [], self.head
        while node:
            out.append(node.value)
            node = node.next
        return out

    def to_list_reverse(self):
        out, node = [], self.tail
        while node:
            out.append(node.value)
            node = node.prev
        return out


class _SNode:
    __slots__ = ("value", "next")

    def __init__(self, value):
        self.value, self.next = value, None


class RefCircularLinkedList:
    """Circular singly linked list that keeps only a ``tail`` pointer.

    ``tail.next`` is the head, so both ends are reachable in O(1) and
    ``push_back`` is just ``push_front`` followed by moving the tail forward.
    Invariant: empty exactly when ``tail is None``; a one-element list has
    ``tail.next is tail``.
    """

    def __init__(self):
        self.tail = None
        self.count = 0

    def push_front(self, x):
        node = _SNode(x)
        if self.tail is None:
            node.next = node
            self.tail = node
        else:
            node.next = self.tail.next
            self.tail.next = node
        self.count += 1

    def push_back(self, x):
        self.push_front(x)
        self.tail = self.tail.next  # the new node becomes the tail

    def pop_front(self):
        if self.tail is None:
            raise IndexError("empty")
        head = self.tail.next
        if head is self.tail:
            self.tail = None
        else:
            self.tail.next = head.next
        self.count -= 1
        return head.value

    def peek_front(self):
        if self.tail is None:
            raise IndexError("empty")
        return self.tail.next.value

    def peek_back(self):
        if self.tail is None:
            raise IndexError("empty")
        return self.tail.value

    def rotate(self, k):
        """Move the head forward ``k`` steps (the old head ends up at the back). O(k mod n)."""
        if k < 0:
            raise ValueError("k must be >= 0")
        if self.tail is None:
            return None
        for _ in range(k % self.count):
            self.tail = self.tail.next

    def cycle(self, n):
        """The first ``n`` values met when walking ``next`` from the head, wrapping around."""
        if n < 0:
            raise ValueError("n must be >= 0")
        out = []
        if self.tail is None:
            return out
        node = self.tail.next
        for _ in range(n):
            out.append(node.value)
            node = node.next
        return out

    def find(self, x):
        if self.tail is None:
            return -1
        node = self.tail.next
        for i in range(self.count):
            if node.value == x:
                return i
            node = node.next
        return -1

    def _remove_after(self, prev):
        victim = prev.next
        if victim is prev:  # last remaining node
            self.tail = None
        else:
            prev.next = victim.next
            if victim is self.tail:
                self.tail = prev
        self.count -= 1
        return victim.value

    def remove(self, x):
        """Remove the FIRST occurrence (counting from the head)."""
        if self.tail is None:
            return False
        prev = self.tail
        for _ in range(self.count):
            if prev.next.value == x:
                self._remove_after(prev)
                return True
            prev = prev.next
        return False

    def josephus(self, k):
        """Remove every k-th node until empty; return values in elimination order.

        Counting starts at the head, which counts as 1. After a removal, counting
        restarts at the node that followed the removed one. The list is empty
        afterwards.
        """
        if k < 1:
            raise ValueError("k must be >= 1")
        order = []
        prev = self.tail
        while self.count:
            for _ in range(k - 1):
                prev = prev.next
            order.append(self._remove_after(prev))
        return order

    def size(self):
        return self.count

    def to_list(self):
        return self.cycle(self.count)


# ==========================================================================
# queue: deque on a circular buffer (the FIFO queue is in generate_fixtures.py)
# ==========================================================================
class RefDeque:
    """Double-ended queue on a circular buffer.

    Capacity starts at 4 and doubles when a push finds the buffer full; it never
    shrinks. Element ``i`` (0-based from the front) lives at
    ``buf[(head + i) % capacity]``. Growing copies the elements in logical
    order into slots ``0..size-1`` and resets ``head`` to 0.
    """

    INITIAL_CAPACITY = 4

    def __init__(self):
        self.buf = [None] * self.INITIAL_CAPACITY
        self.head = 0
        self.count = 0

    def _grow(self):
        self.buf = self.to_list() + [None] * len(self.buf)
        self.head = 0

    def push_back(self, x):
        if self.count == len(self.buf):
            self._grow()
        self.buf[(self.head + self.count) % len(self.buf)] = x
        self.count += 1

    def push_front(self, x):
        if self.count == len(self.buf):
            self._grow()
        # Floored modulo: (0 - 1) % 4 == 3. In languages where % can return a
        # negative number, add the capacity before taking the remainder.
        self.head = (self.head - 1) % len(self.buf)
        self.buf[self.head] = x
        self.count += 1

    def pop_front(self):
        if self.count == 0:
            raise IndexError("empty")
        x = self.buf[self.head]
        self.buf[self.head] = None
        self.head = (self.head + 1) % len(self.buf)
        self.count -= 1
        return x

    def pop_back(self):
        if self.count == 0:
            raise IndexError("empty")
        i = (self.head + self.count - 1) % len(self.buf)
        x = self.buf[i]
        self.buf[i] = None
        self.count -= 1
        return x

    def peek_front(self):
        if self.count == 0:
            raise IndexError("empty")
        return self.buf[self.head]

    def peek_back(self):
        if self.count == 0:
            raise IndexError("empty")
        return self.buf[(self.head + self.count - 1) % len(self.buf)]

    def get(self, i):
        _check_index(i, self.count)
        return self.buf[(self.head + i) % len(self.buf)]

    def size(self):
        return self.count

    def is_empty(self):
        return self.count == 0

    def capacity(self):
        return len(self.buf)

    def to_list(self):
        return [self.buf[(self.head + i) % len(self.buf)] for i in range(self.count)]


# ==========================================================================
# hashtable: separate chaining and open addressing with linear probing
# ==========================================================================
# Keys are integers, values are integers. The fixtures only observe
# put/get/remove/contains/size and *sorted* keys/items, plus ``capacity``. The
# capacity is the one place where the resize policy (and, for linear probing,
# tombstone reuse and therefore the bucket function) becomes observable, so
# both are fixed precisely here and in the spec:
#
#   bucket(key, capacity) = key mod capacity, FLOORED (result in [0, capacity)),
#                           so bucket(-1, 8) == 7.
#   initial capacity 8, maximum load factor 3/4 compared in integers:
#   a new key may be stored only if 4 * (occupied + 1) <= 3 * capacity.
HASH_INITIAL_CAPACITY = 8


def bucket_index(key, capacity):
    """Floored modulo. Python's % already floors; C-family languages need ((k % c) + c) % c."""
    return key % capacity


class RefChainingHashTable:
    """Separate chaining: each bucket is a list of [key, value] pairs.

    Resize rule: before storing a NEW key, if ``4 * (size + 1) > 3 * capacity``
    the capacity doubles and every entry is re-bucketed (buckets visited 0..cap-1,
    each chain front to back, each entry appended to its new chain). Updating an
    existing key never resizes. The table never shrinks.
    """

    def __init__(self):
        self.buckets = [[] for _ in range(HASH_INITIAL_CAPACITY)]
        self.count = 0

    def _chain(self, key):
        return self.buckets[bucket_index(key, len(self.buckets))]

    def _grow(self):
        old = self.buckets
        self.buckets = [[] for _ in range(2 * len(old))]
        for chain in old:
            for key, value in chain:
                self._chain(key).append([key, value])

    def put(self, key, value):
        """Insert or update. Returns True when the key was new, False when its value was replaced."""
        for entry in self._chain(key):
            if entry[0] == key:
                entry[1] = value
                return False
        if 4 * (self.count + 1) > 3 * len(self.buckets):
            self._grow()
        self._chain(key).append([key, value])  # new entries go to the END of the chain
        self.count += 1
        return True

    def get(self, key):
        for k, v in self._chain(key):
            if k == key:
                return v
        raise KeyError(key)

    def contains(self, key):
        return any(k == key for k, _ in self._chain(key))

    def remove(self, key):
        chain = self._chain(key)
        for i, (k, _) in enumerate(chain):
            if k == key:
                del chain[i]
                self.count -= 1
                return True
        return False

    def size(self):
        return self.count

    def is_empty(self):
        return self.count == 0

    def capacity(self):
        return len(self.buckets)

    def keys(self):
        return sorted(k for chain in self.buckets for k, _ in chain)

    def items(self):
        return sorted([k, v] for chain in self.buckets for k, v in chain)


class _Tombstone:
    """Marks a slot whose entry was removed. Probing must walk PAST it."""

    def __repr__(self):
        return "TOMBSTONE"


TOMBSTONE = _Tombstone()


class RefLinearProbingHashTable:
    """Open addressing with linear probing and tombstones.

    A slot is EMPTY (None), a TOMBSTONE, or an entry [key, value]. Probing
    starts at ``bucket(key)`` and steps +1 (wrapping). Lookups stop at the first
    EMPTY slot; a tombstone does not stop them, which is exactly why removal
    must leave a tombstone instead of an EMPTY slot.

    put(key, value), exact algorithm:
      1. Probe from bucket(key) until an EMPTY slot or the key. Remember the
         first tombstone met. If the key is found, update it: return False.
      2. The key is new. If ``4 * (size + tombstones + 1) > 3 * capacity``
         rebuild the table: the new capacity is ``2 * capacity`` if
         ``4 * (size + 1) > 3 * capacity``, otherwise the SAME capacity (the
         rebuild only clears tombstones). Rebuilding re-inserts live entries in
         old slot order 0..cap-1 into an all-EMPTY table. Then probe again and
         store the key in the first EMPTY slot.
      3. Without a rebuild, store the key in the first tombstone met in step 1
         (tombstones - 1) or else in the EMPTY slot that ended the probe.
    Return True.
    """

    def __init__(self):
        self.slots = [None] * HASH_INITIAL_CAPACITY
        self.count = 0
        self.tombstones = 0

    def _probe(self, key):
        """Yield slot indices in probe order. Terminates because the table is never full."""
        cap = len(self.slots)
        i = bucket_index(key, cap)
        for _ in range(cap):
            yield i
            i = (i + 1) % cap

    def _find(self, key):
        for i in self._probe(key):
            slot = self.slots[i]
            if slot is None:
                return -1
            if slot is not TOMBSTONE and slot[0] == key:
                return i
        return -1

    def _rebuild(self, capacity):
        old = self.slots
        self.slots = [None] * capacity
        self.tombstones = 0
        for slot in old:
            if slot is not None and slot is not TOMBSTONE:
                self._store_in_first_empty(slot[0], slot[1])

    def _store_in_first_empty(self, key, value):
        for i in self._probe(key):
            if self.slots[i] is None:
                self.slots[i] = [key, value]
                return

    def put(self, key, value):
        first_tombstone, empty = -1, -1
        for i in self._probe(key):
            slot = self.slots[i]
            if slot is None:
                empty = i
                break
            if slot is TOMBSTONE:
                if first_tombstone < 0:
                    first_tombstone = i
            elif slot[0] == key:
                slot[1] = value
                return False
        cap = len(self.slots)
        if 4 * (self.count + self.tombstones + 1) > 3 * cap:
            self._rebuild(2 * cap if 4 * (self.count + 1) > 3 * cap else cap)
            self._store_in_first_empty(key, value)
        elif first_tombstone >= 0:
            self.slots[first_tombstone] = [key, value]
            self.tombstones -= 1
        else:
            self.slots[empty] = [key, value]
        self.count += 1
        return True

    def get(self, key):
        i = self._find(key)
        if i < 0:
            raise KeyError(key)
        return self.slots[i][1]

    def contains(self, key):
        return self._find(key) >= 0

    def remove(self, key):
        i = self._find(key)
        if i < 0:
            return False
        self.slots[i] = TOMBSTONE
        self.count -= 1
        self.tombstones += 1
        return True

    def size(self):
        return self.count

    def is_empty(self):
        return self.count == 0

    def capacity(self):
        return len(self.slots)

    def _entries(self):
        return [s for s in self.slots if s is not None and s is not TOMBSTONE]

    def keys(self):
        return sorted(s[0] for s in self._entries())

    def items(self):
        return sorted([s[0], s[1]] for s in self._entries())


# ==========================================================================
# heap: min-heap, max-heap, stable priority queue
# ==========================================================================
class _BinaryHeap:
    """Array-backed binary heap ordered by ``before(a, b)`` ("a must come out first").

    Children of i are 2i+1 and 2i+2, the parent of i is (i-1)//2. The fixtures
    only observe pop order, never the array layout, so sift tie-breaks are free.
    """

    def __init__(self, before):
        self.a = []
        self.before = before

    def _sift_up(self, i):
        while i > 0:
            parent = (i - 1) // 2
            if not self.before(self.a[i], self.a[parent]):
                break
            self.a[i], self.a[parent] = self.a[parent], self.a[i]
            i = parent

    def _sift_down(self, i):
        n = len(self.a)
        while True:
            best, left, right = i, 2 * i + 1, 2 * i + 2
            if left < n and self.before(self.a[left], self.a[best]):
                best = left
            if right < n and self.before(self.a[right], self.a[best]):
                best = right
            if best == i:
                return
            self.a[i], self.a[best] = self.a[best], self.a[i]
            i = best

    def push(self, x):
        self.a.append(x)
        self._sift_up(len(self.a) - 1)

    def pop(self):
        if not self.a:
            raise IndexError("empty")
        top = self.a[0]
        last = self.a.pop()
        if self.a:
            self.a[0] = last
            self._sift_down(0)
        return top

    def peek(self):
        if not self.a:
            raise IndexError("empty")
        return self.a[0]

    def heapify(self, items):
        """Replace the contents with ``items`` in O(n): sift down every internal node, last first."""
        self.a = list(items)
        for i in range(len(self.a) // 2 - 1, -1, -1):
            self._sift_down(i)

    def size(self):
        return len(self.a)

    def is_empty(self):
        return not self.a

    def drain(self):
        """Pop everything; the heap is empty afterwards."""
        out = []
        while self.a:
            out.append(self.pop())
        return out


class RefMinHeap(_BinaryHeap):
    def __init__(self):
        super().__init__(lambda x, y: x < y)


class RefMaxHeap(_BinaryHeap):
    def __init__(self):
        super().__init__(lambda x, y: x > y)


class RefPriorityQueue:
    """Min-priority queue of (priority, value) with FIFO order among equal priorities.

    Stability comes from an insertion counter: entries are ordered by
    (priority, sequence number). A plain binary heap is NOT stable on its own.
    """

    def __init__(self):
        self.heap = _BinaryHeap(lambda x, y: (x[0], x[1]) < (y[0], y[1]))
        self.seq = 0

    def push(self, priority, value):
        self.heap.push((priority, self.seq, value))
        self.seq += 1

    def pop(self):
        p, _, v = self.heap.pop()
        return [p, v]

    def peek(self):
        p, _, v = self.heap.peek()
        return [p, v]

    def size(self):
        return self.heap.size()

    def is_empty(self):
        return self.heap.is_empty()

    def drain(self):
        return [[p, v] for p, _, v in self.heap.drain()]


# ==========================================================================
# binarytree: built from a level-order list with nulls
# ==========================================================================
class _TNode:
    __slots__ = ("value", "left", "right")

    def __init__(self, value):
        self.value, self.left, self.right = value, None, None


def build_from_level_order(values):
    """LeetCode-style level order: ``[1, null, 2, 3]`` is 1 with right child 2 whose left child is 3.

    Entry 0 is the root (null or an empty list gives the empty tree). Then the
    created nodes are taken in FIFO order and each consumes the next two entries
    as its left and right child (null = no child). A null never gets children.
    Missing trailing entries count as null. Entries left over once no node is
    waiting for children must all be null, otherwise the list is invalid
    (ValueError): such a value would have no parent.
    """
    if not values or values[0] is None:
        if any(v is not None for v in values):
            raise ValueError("value without a parent")
        return None
    root = _TNode(values[0])
    queue, i = [root], 1
    head = 0  # index into queue: avoids O(n) pops from the front
    while head < len(queue) and i < len(values):
        node = queue[head]
        head += 1
        for side in ("left", "right"):
            if i < len(values) and values[i] is not None:
                child = _TNode(values[i])
                setattr(node, side, child)
                queue.append(child)
            i += 1
    if any(v is not None for v in values[i:]):
        raise ValueError("value without a parent")
    return root


class RefBinaryTree:
    """A plain (unordered) binary tree: traversals, height, size, mirror, LCA."""

    def __init__(self, level_order=()):
        self.root = build_from_level_order(list(level_order))

    def size(self):
        def count(n):
            return 0 if n is None else 1 + count(n.left) + count(n.right)

        return count(self.root)

    def height(self):
        """Number of NODES on the longest root-to-leaf path: empty 0, single node 1 (same as the BST)."""
        def h(n):
            return 0 if n is None else 1 + max(h(n.left), h(n.right))

        return h(self.root)

    # -- recursive traversals ------------------------------------------------
    def preorder(self):
        out = []

        def walk(n):
            if n:
                out.append(n.value)
                walk(n.left)
                walk(n.right)

        walk(self.root)
        return out

    def inorder(self):
        out = []

        def walk(n):
            if n:
                walk(n.left)
                out.append(n.value)
                walk(n.right)

        walk(self.root)
        return out

    def postorder(self):
        out = []

        def walk(n):
            if n:
                walk(n.left)
                walk(n.right)
                out.append(n.value)

        walk(self.root)
        return out

    # -- iterative traversals (explicit stack; must equal the recursive ones) -
    def preorder_iterative(self):
        out, stack = [], [self.root] if self.root else []
        while stack:
            n = stack.pop()
            out.append(n.value)
            # Push right first so that left is popped (visited) first.
            if n.right:
                stack.append(n.right)
            if n.left:
                stack.append(n.left)
        return out

    def inorder_iterative(self):
        out, stack, n = [], [], self.root
        while stack or n:
            while n:  # go as far left as possible, remembering the path
                stack.append(n)
                n = n.left
            n = stack.pop()
            out.append(n.value)
            n = n.right
        return out

    def postorder_iterative(self):
        # One stack plus "last visited": a node is emitted only after its right
        # subtree is done. (The two-stack trick is fine too; the output is the same.)
        out, stack, n, last = [], [], self.root, None
        while stack or n:
            if n:
                stack.append(n)
                n = n.left
                continue
            top = stack[-1]
            if top.right and last is not top.right:
                n = top.right
            else:
                out.append(top.value)
                last = stack.pop()
        return out

    def level_order(self):
        """List of levels, top to bottom, each left to right: [[1], [2, 3], [4]]."""
        levels, current = [], [self.root] if self.root else []
        while current:
            levels.append([n.value for n in current])
            current = [c for n in current for c in (n.left, n.right) if c]
        return levels

    def to_level_order(self):
        """Inverse of the constructor: BFS emitting a value per node and null per missing
        child of a node, then trailing nulls trimmed. Empty tree -> []."""
        out, queue, head = [], [self.root] if self.root else [], 0
        while head < len(queue):
            n = queue[head]
            head += 1
            if n is None:
                out.append(None)
                continue
            out.append(n.value)
            queue.extend((n.left, n.right))
        while out and out[-1] is None:
            out.pop()
        return out

    def mirror(self):
        """Swap left and right children everywhere, in place."""
        def flip(n):
            if n:
                n.left, n.right = flip(n.right), flip(n.left)
            return n

        flip(self.root)

    def lca(self, a, b):
        """Lowest common ancestor of the nodes holding ``a`` and ``b``.

        Each value is located by its FIRST occurrence in preorder (only matters
        with duplicates; the fixtures use distinct values). A value that is not
        in the tree is an error. A node is its own ancestor: lca(x, x) == x and
        lca(parent, child) == parent.
        """
        def path_to(target):
            path = []

            def walk(n):
                if n is None:
                    return False
                path.append(n)
                if n.value == target or walk(n.left) or walk(n.right):
                    return True
                path.pop()
                return False

            if not walk(self.root):
                raise KeyError(target)
            return path

        pa, pb = path_to(a), path_to(b)
        answer = None
        for x, y in zip(pa, pb):
            if x is not y:
                break
            answer = x
        return answer.value


# ==========================================================================
# balancedtree: AVL and red-black (CLRS)
# ==========================================================================
# Which rebalancing cases the fixture scripts reach. extend() asserts that every
# case below is exercised, so trimming a fixture can never silently drop, say,
# the mirror image of red-black delete case 3. Recording is a no-op for
# implementers' purposes; it is not part of the contract.
CASES_SEEN = set()
ALL_BALANCE_CASES = (
    {f"avl {op} {kind}" for op in ("insert", "remove") for kind in ("LL", "LR", "RR", "RL")}
    | {"avl remove LL with balanced child", "avl remove RR with balanced child"}
    | {f"rb insert case {c} {side}" for c in (1, 2, 3) for side in ("left", "right")}
    | {f"rb delete case {c} {side}" for c in (1, 2, 3, 4) for side in ("left", "right")}
)


class _AvlNode:
    __slots__ = ("value", "left", "right", "height")

    def __init__(self, value):
        self.value, self.left, self.right, self.height = value, None, None, 1


def _h(n):
    return n.height if n else 0


class RefAvlTree:
    """AVL tree, recursive insert/remove with the four textbook rotations.

    balance(n) = height(left) - height(right). After an insert or remove, every
    node on the way back up is rebalanced with exactly these rules (they make
    the shape deterministic, which is why the fixtures can compare preorder):

      balance > 1  and balance(left)  >= 0 -> rotate right
      balance > 1  and balance(left)  <  0 -> rotate left at left child, then right
      balance < -1 and balance(right) <= 0 -> rotate left
      balance < -1 and balance(right) >  0 -> rotate right at right child, then left

    The ``>= 0`` / ``<= 0`` cases only matter on removal, where a child can be
    perfectly balanced; a single rotation is the right fix there. Removing a
    node with two children copies its in-order SUCCESSOR (minimum of the right
    subtree) into it and then removes the successor from the right subtree,
    exactly like the unbalanced BST. Duplicates are rejected.
    """

    def __init__(self):
        self.root = None
        self.count = 0

    @staticmethod
    def _update(n):
        n.height = 1 + max(_h(n.left), _h(n.right))

    @staticmethod
    def _balance(n):
        return _h(n.left) - _h(n.right)

    def _rotate_right(self, y):
        x = y.left
        y.left, x.right = x.right, y
        self._update(y)
        self._update(x)
        return x

    def _rotate_left(self, x):
        y = x.right
        x.right, y.left = y.left, x
        self._update(x)
        self._update(y)
        return y

    def _rebalance(self, n, op):
        self._update(n)
        b = self._balance(n)
        if b > 1:
            child = self._balance(n.left)
            if child < 0:
                CASES_SEEN.add(f"avl {op} LR")
                n.left = self._rotate_left(n.left)
            else:
                CASES_SEEN.add(f"avl {op} LL")
                if child == 0:
                    CASES_SEEN.add(f"avl {op} LL with balanced child")
            return self._rotate_right(n)
        if b < -1:
            child = self._balance(n.right)
            if child > 0:
                CASES_SEEN.add(f"avl {op} RL")
                n.right = self._rotate_right(n.right)
            else:
                CASES_SEEN.add(f"avl {op} RR")
                if child == 0:
                    CASES_SEEN.add(f"avl {op} RR with balanced child")
            return self._rotate_left(n)
        return n

    def insert(self, x):
        added = [False]

        def rec(n):
            if n is None:
                added[0] = True
                return _AvlNode(x)
            if x == n.value:
                return n
            if x < n.value:
                n.left = rec(n.left)
            else:
                n.right = rec(n.right)
            return self._rebalance(n, "insert")

        self.root = rec(self.root)
        self.count += added[0]
        return added[0]

    def remove(self, x):
        removed = [False]

        def rec(n, x):
            if n is None:
                return None
            if x < n.value:
                n.left = rec(n.left, x)
            elif x > n.value:
                n.right = rec(n.right, x)
            else:
                removed[0] = True
                if n.left is None:
                    return n.right
                if n.right is None:
                    return n.left
                succ = n.right
                while succ.left:
                    succ = succ.left
                n.value = succ.value
                n.right = rec(n.right, succ.value)
            return self._rebalance(n, "remove")

        self.root = rec(self.root, x)
        self.count -= removed[0]
        return removed[0]

    def contains(self, x):
        n = self.root
        while n:
            if x == n.value:
                return True
            n = n.left if x < n.value else n.right
        return False

    def size(self):
        return self.count

    def height(self):
        return _h(self.root)

    def min(self):
        if not self.root:
            raise ValueError("empty")
        n = self.root
        while n.left:
            n = n.left
        return n.value

    def max(self):
        if not self.root:
            raise ValueError("empty")
        n = self.root
        while n.right:
            n = n.right
        return n.value

    def inorder(self):
        out = []

        def walk(n):
            if n:
                walk(n.left)
                out.append(n.value)
                walk(n.right)

        walk(self.root)
        return out

    def preorder(self):
        out = []

        def walk(n):
            if n:
                out.append(n.value)
                walk(n.left)
                walk(n.right)

        walk(self.root)
        return out

    def validate(self):
        """BST order, stored heights correct, every |balance| <= 1, count matches."""
        def check(n, lo, hi):
            # returns (ok, height, size)
            if n is None:
                return True, 0, 0
            if (lo is not None and n.value <= lo) or (hi is not None and n.value >= hi):
                return False, 0, 0
            ok_l, hl, sl = check(n.left, lo, n.value)
            ok_r, hr, sr = check(n.right, n.value, hi)
            h = 1 + max(hl, hr)
            ok = ok_l and ok_r and abs(hl - hr) <= 1 and n.height == h
            return ok, h, 1 + sl + sr

        ok, _, size = check(self.root, None, None)
        return ok and size == self.count


RED, BLACK = "R", "B"



class _RbNode:
    __slots__ = ("value", "color", "left", "right", "parent")

    def __init__(self, value, color, nil):
        self.value, self.color = value, color
        self.left = self.right = self.parent = nil


class RefRedBlackTree:
    """Red-black tree following CLRS (3rd/4th ed.) RB-INSERT and RB-DELETE literally.

    A single black sentinel ``nil`` stands for every leaf and for the root's
    parent, as in the book. Fixed choices that make the shape and colours
    deterministic (and therefore exact fixtures):

    * insert: new node is red, then RB-INSERT-FIXUP (uncle red -> recolour;
      uncle black -> one or two rotations), finally colour the root black.
    * delete: a node with two children is replaced by its in-order SUCCESSOR
      (minimum of the right subtree), which takes over the deleted node's
      colour; RB-DELETE-FIXUP runs if the removed colour was black.
      Implementations may copy the successor's value into the node instead of
      relinking nodes; the resulting values and colours are identical.

    Duplicates are rejected.
    """

    def __init__(self):
        self.nil = _RbNode(None, BLACK, None)
        self.nil.left = self.nil.right = self.nil.parent = self.nil
        self.root = self.nil
        self.count = 0

    # -- rotations (CLRS LEFT-ROTATE / RIGHT-ROTATE) -----------------------
    def _left_rotate(self, x):
        y = x.right
        x.right = y.left
        if y.left is not self.nil:
            y.left.parent = x
        y.parent = x.parent
        if x.parent is self.nil:
            self.root = y
        elif x is x.parent.left:
            x.parent.left = y
        else:
            x.parent.right = y
        y.left = x
        x.parent = y

    def _right_rotate(self, x):
        y = x.left
        x.left = y.right
        if y.right is not self.nil:
            y.right.parent = x
        y.parent = x.parent
        if x.parent is self.nil:
            self.root = y
        elif x is x.parent.right:
            x.parent.right = y
        else:
            x.parent.left = y
        y.right = x
        x.parent = y

    def _find(self, x):
        n = self.root
        while n is not self.nil:
            if x == n.value:
                return n
            n = n.left if x < n.value else n.right
        return None

    # -- insert -------------------------------------------------------------
    def insert(self, x):
        parent, n = self.nil, self.root
        while n is not self.nil:
            if x == n.value:
                return False
            parent = n
            n = n.left if x < n.value else n.right
        z = _RbNode(x, RED, self.nil)
        z.parent = parent
        if parent is self.nil:
            self.root = z
        elif x < parent.value:
            parent.left = z
        else:
            parent.right = z
        self._insert_fixup(z)
        self.count += 1
        return True

    def _insert_fixup(self, z):
        while z.parent.color == RED:
            if z.parent is z.parent.parent.left:
                y = z.parent.parent.right  # uncle
                if y.color == RED:  # case 1: recolour and move up
                    CASES_SEEN.add("rb insert case 1 left")
                    z.parent.color = BLACK
                    y.color = BLACK
                    z.parent.parent.color = RED
                    z = z.parent.parent
                else:
                    if z is z.parent.right:  # case 2: make it case 3
                        CASES_SEEN.add("rb insert case 2 left")
                        z = z.parent
                        self._left_rotate(z)
                    CASES_SEEN.add("rb insert case 3 left")
                    z.parent.color = BLACK  # case 3
                    z.parent.parent.color = RED
                    self._right_rotate(z.parent.parent)
            else:  # mirror image
                y = z.parent.parent.left
                if y.color == RED:
                    CASES_SEEN.add("rb insert case 1 right")
                    z.parent.color = BLACK
                    y.color = BLACK
                    z.parent.parent.color = RED
                    z = z.parent.parent
                else:
                    if z is z.parent.left:
                        CASES_SEEN.add("rb insert case 2 right")
                        z = z.parent
                        self._right_rotate(z)
                    CASES_SEEN.add("rb insert case 3 right")
                    z.parent.color = BLACK
                    z.parent.parent.color = RED
                    self._left_rotate(z.parent.parent)
        self.root.color = BLACK

    # -- delete -------------------------------------------------------------
    def _transplant(self, u, v):
        if u.parent is self.nil:
            self.root = v
        elif u is u.parent.left:
            u.parent.left = v
        else:
            u.parent.right = v
        v.parent = u.parent  # assigned even when v is the sentinel (CLRS relies on it)

    def _minimum(self, n):
        while n.left is not self.nil:
            n = n.left
        return n

    def remove(self, x):
        z = self._find(x)
        if z is None:
            return False
        y, y_original_color = z, z.color
        if z.left is self.nil:
            xnode = z.right
            self._transplant(z, z.right)
        elif z.right is self.nil:
            xnode = z.left
            self._transplant(z, z.left)
        else:
            y = self._minimum(z.right)  # in-order successor
            y_original_color = y.color
            xnode = y.right
            if y.parent is z:
                xnode.parent = y
            else:
                self._transplant(y, y.right)
                y.right = z.right
                y.right.parent = y
            self._transplant(z, y)
            y.left = z.left
            y.left.parent = y
            y.color = z.color
        if y_original_color == BLACK:
            self._delete_fixup(xnode)
        self.count -= 1
        return True

    def _delete_fixup(self, x):
        while x is not self.root and x.color == BLACK:
            if x is x.parent.left:
                w = x.parent.right  # sibling
                if w.color == RED:  # case 1
                    CASES_SEEN.add("rb delete case 1 left")
                    w.color = BLACK
                    x.parent.color = RED
                    self._left_rotate(x.parent)
                    w = x.parent.right
                if w.left.color == BLACK and w.right.color == BLACK:  # case 2
                    CASES_SEEN.add("rb delete case 2 left")
                    w.color = RED
                    x = x.parent
                else:
                    if w.right.color == BLACK:  # case 3
                        CASES_SEEN.add("rb delete case 3 left")
                        w.left.color = BLACK
                        w.color = RED
                        self._right_rotate(w)
                        w = x.parent.right
                    CASES_SEEN.add("rb delete case 4 left")
                    w.color = x.parent.color  # case 4
                    x.parent.color = BLACK
                    w.right.color = BLACK
                    self._left_rotate(x.parent)
                    x = self.root
            else:  # mirror image
                w = x.parent.left
                if w.color == RED:
                    CASES_SEEN.add("rb delete case 1 right")
                    w.color = BLACK
                    x.parent.color = RED
                    self._right_rotate(x.parent)
                    w = x.parent.left
                if w.right.color == BLACK and w.left.color == BLACK:
                    CASES_SEEN.add("rb delete case 2 right")
                    w.color = RED
                    x = x.parent
                else:
                    if w.left.color == BLACK:
                        CASES_SEEN.add("rb delete case 3 right")
                        w.right.color = BLACK
                        w.color = RED
                        self._left_rotate(w)
                        w = x.parent.left
                    CASES_SEEN.add("rb delete case 4 right")
                    w.color = x.parent.color
                    x.parent.color = BLACK
                    w.left.color = BLACK
                    self._right_rotate(x.parent)
                    x = self.root
        x.color = BLACK

    # -- queries ------------------------------------------------------------
    def contains(self, x):
        return self._find(x) is not None

    def size(self):
        return self.count

    def height(self):
        """Nodes on the longest root-to-leaf path (sentinel leaves not counted); empty 0."""
        def h(n):
            return 0 if n is self.nil else 1 + max(h(n.left), h(n.right))

        return h(self.root)

    def black_height(self):
        """Black nodes on any path from the root down to a nil leaf, root included, nil
        excluded. Empty tree 0, a single (black) root 1."""
        n, bh = self.root, 0
        while n is not self.nil:
            bh += n.color == BLACK
            n = n.left
        return bh

    def min(self):
        if self.root is self.nil:
            raise ValueError("empty")
        return self._minimum(self.root).value

    def max(self):
        if self.root is self.nil:
            raise ValueError("empty")
        n = self.root
        while n.right is not self.nil:
            n = n.right
        return n.value

    def inorder(self):
        out = []

        def walk(n):
            if n is not self.nil:
                walk(n.left)
                out.append(n.value)
                walk(n.right)

        walk(self.root)
        return out

    def preorder_colors(self):
        """Preorder as [value, "R" | "B"] pairs: pins down both shape and colours."""
        out = []

        def walk(n):
            if n is not self.nil:
                out.append([n.value, n.color])
                walk(n.left)
                walk(n.right)

        walk(self.root)
        return out

    def validate(self):
        """Root black, no red node with a red child, equal black height on every path,
        strict BST order, parent links consistent, count matches."""
        if self.root.color != BLACK:
            return False

        def check(n, lo, hi):
            # returns (ok, black_height, size)
            if n is self.nil:
                return True, 0, 0
            if (lo is not None and n.value <= lo) or (hi is not None and n.value >= hi):
                return False, 0, 0
            for child in (n.left, n.right):
                if child is not self.nil and child.parent is not n:
                    return False, 0, 0
                if n.color == RED and child.color == RED:
                    return False, 0, 0
            ok_l, bl, sl = check(n.left, lo, n.value)
            ok_r, br, sr = check(n.right, n.value, hi)
            return ok_l and ok_r and bl == br, bl + (n.color == BLACK), 1 + sl + sr

        ok, _, size = check(self.root, None, None)
        return ok and size == self.count


# ==========================================================================
# trie
# ==========================================================================
class _TrieNode:
    __slots__ = ("children", "is_word")

    def __init__(self):
        self.children = {}  # char -> _TrieNode; order irrelevant, outputs are sorted
        self.is_word = False


class RefTrie:
    """Prefix tree over ASCII strings. The empty string is a valid word (stored at the root).

    ``delete`` prunes every node that no longer lies on the path of a stored
    word, so ``node_count`` (root included, always >= 1) equals 1 + the number
    of distinct non-empty prefixes of the stored words, and ``starts_with(p)``
    is true exactly when some stored word starts with ``p``.
    """

    def __init__(self):
        self.root = _TrieNode()
        self.words = 0

    def _walk(self, s):
        n = self.root
        for ch in s:
            n = n.children.get(ch)
            if n is None:
                return None
        return n

    def insert(self, word):
        """True if the word was new."""
        n = self.root
        for ch in word:
            n = n.children.setdefault(ch, _TrieNode())
        if n.is_word:
            return False
        n.is_word = True
        self.words += 1
        return True

    def search(self, word):
        n = self._walk(word)
        return n is not None and n.is_word

    def starts_with(self, prefix):
        # Equivalent to count_prefix(prefix) > 0. Walking the nodes is enough
        # because of pruning, except at the root of an empty trie.
        return self.count_prefix(prefix) > 0

    def delete(self, word):
        """True if the word was present. Prunes nodes that no longer lead to a word."""
        def rec(n, depth):
            if depth == len(word):
                if not n.is_word:
                    return False
                n.is_word = False
                return True
            child = n.children.get(word[depth])
            if child is None or not rec(child, depth + 1):
                return False
            if not child.is_word and not child.children:
                del n.children[word[depth]]
            return True

        if rec(self.root, 0):
            self.words -= 1
            return True
        return False

    def _collect(self, n, prefix, out):
        if n.is_word:
            out.append(prefix)
        for ch in sorted(n.children):  # ASCII order gives sorted output for free
            self._collect(n.children[ch], prefix + ch, out)

    def autocomplete(self, prefix):
        """All stored words starting with ``prefix``, sorted by ASCII code (the prefix itself included if stored)."""
        n = self._walk(prefix)
        out = []
        if n is not None:
            self._collect(n, prefix, out)
        return out

    def count_prefix(self, prefix):
        return len(self.autocomplete(prefix))

    def size(self):
        return self.words

    def node_count(self):
        def count(n):
            return 1 + sum(count(c) for c in n.children.values())

        return count(self.root)


# ==========================================================================
# graph: adjacency list and adjacency matrix, one interface
# ==========================================================================
class _GraphBase:
    """Simple graph on vertices 0..n-1: no self-loops, no parallel edges, unweighted.

    Both representations must give identical answers, so every listing is
    sorted: ``neighbors(u)`` ascending, ``edges()`` lexicographic with ``u < v``
    for undirected graphs (each undirected edge listed once).
    """

    def __init__(self, n, directed):
        if n < 0:
            raise ValueError("n must be >= 0")
        self.n, self.directed = n, directed
        self.m = 0

    def _check(self, *vs):
        for v in vs:
            _check_index(v, self.n)

    def vertex_count(self):
        return self.n

    def edge_count(self):
        return self.m

    def degree(self, u):
        """Undirected: number of neighbours. Directed: out-degree."""
        return len(self.neighbors(u))

    def in_degree(self, u):
        """Directed: number of edges INTO u. Undirected: same as degree."""
        self._check(u)
        return sum(1 for v in range(self.n) if self.has_edge(v, u))

    def edges(self):
        out = []
        for u in range(self.n):
            for v in self.neighbors(u):
                if self.directed or u < v:
                    out.append([u, v])
        return out


class RefAdjacencyListGraph(_GraphBase):
    def __init__(self, n, directed):
        super().__init__(n, directed)
        self.adj = [[] for _ in range(n)]  # insertion order kept; neighbors() sorts

    def add_edge(self, u, v):
        """True if added; False if it already existed; error on a self-loop or bad vertex."""
        self._check(u, v)
        if u == v:
            raise ValueError("self-loop")
        if v in self.adj[u]:
            return False
        self.adj[u].append(v)
        if not self.directed:
            self.adj[v].append(u)
        self.m += 1
        return True

    def remove_edge(self, u, v):
        self._check(u, v)
        if v not in self.adj[u]:
            return False
        self.adj[u].remove(v)
        if not self.directed:
            self.adj[v].remove(u)
        self.m -= 1
        return True

    def has_edge(self, u, v):
        self._check(u, v)
        return v in self.adj[u]

    def neighbors(self, u):
        self._check(u)
        return sorted(self.adj[u])


class RefAdjacencyMatrixGraph(_GraphBase):
    def __init__(self, n, directed):
        super().__init__(n, directed)
        self.mat = [[False] * n for _ in range(n)]

    def add_edge(self, u, v):
        self._check(u, v)
        if u == v:
            raise ValueError("self-loop")
        if self.mat[u][v]:
            return False
        self.mat[u][v] = True
        if not self.directed:
            self.mat[v][u] = True
        self.m += 1
        return True

    def remove_edge(self, u, v):
        self._check(u, v)
        if not self.mat[u][v]:
            return False
        self.mat[u][v] = False
        if not self.directed:
            self.mat[v][u] = False
        self.m -= 1
        return True

    def has_edge(self, u, v):
        self._check(u, v)
        return self.mat[u][v]

    def neighbors(self, u):
        self._check(u)
        return [v for v in range(self.n) if self.mat[u][v]]


# ==========================================================================
# disjointset
# ==========================================================================
class RefDisjointSet:
    """Union-find on 0..n-1 with union by rank and path compression.

    union(a, b), exact rule (it decides which root ``find`` reports, and the
    fixtures compare ``find`` results):
        ra, rb = find(a), find(b); if ra == rb: return False
        if rank[ra] < rank[rb]: parent[ra] = rb
        elif rank[ra] > rank[rb]: parent[rb] = ra
        else: parent[rb] = ra; rank[ra] += 1      # tie: a's root wins
    Path compression (full or halving) never changes which node is the root.
    """

    def __init__(self, n):
        if n < 0:
            raise ValueError("n must be >= 0")
        self.parent = list(range(n))
        self.rank = [0] * n
        self.set_size = [1] * n  # valid at roots only
        self.sets = n

    def find(self, x):
        _check_index(x, len(self.parent))
        root = x
        while self.parent[root] != root:
            root = self.parent[root]
        while self.parent[x] != root:  # second pass: point every node on the path at the root
            self.parent[x], x = root, self.parent[x]
        return root

    def union(self, a, b):
        ra, rb = self.find(a), self.find(b)
        if ra == rb:
            return False
        if self.rank[ra] < self.rank[rb]:
            ra, rb = rb, ra  # now ra is the root that stays a root
        elif self.rank[ra] == self.rank[rb]:
            self.rank[ra] += 1
        self.parent[rb] = ra
        self.set_size[ra] += self.set_size[rb]
        self.sets -= 1
        return True

    def connected(self, a, b):
        return self.find(a) == self.find(b)

    def count(self):
        return self.sets

    def size_of(self, x):
        return self.set_size[self.find(x)]

    def groups(self):
        """Every set as an ascending list; sets ordered by their smallest element."""
        by_root = {}
        for x in range(len(self.parent)):
            by_root.setdefault(self.find(x), []).append(x)
        return sorted(by_root.values())


# ==========================================================================
# rangequery: segment tree and Fenwick tree
# ==========================================================================
def _check_range(l, r, n):
    """Inclusive range [l, r]; an empty or reversed range is an error."""
    if not (0 <= l <= r < n):
        raise IndexError((l, r))


class RefSegmentTree:
    """Recursive segment tree over an integer array: range sum and range min, point assignment.

    Node 1 covers [0, n-1]; node k has children 2k and 2k+1 covering the two
    halves split at mid = (lo + hi) // 2. Arrays of size 4n are always enough.
    """

    def __init__(self, values):
        self.n = len(values)
        self.values = list(values)
        self.sums = [0] * (4 * max(self.n, 1))
        self.mins = [0] * (4 * max(self.n, 1))
        if self.n:
            self._build(1, 0, self.n - 1)

    def _pull(self, k):
        self.sums[k] = self.sums[2 * k] + self.sums[2 * k + 1]
        self.mins[k] = min(self.mins[2 * k], self.mins[2 * k + 1])

    def _build(self, k, lo, hi):
        if lo == hi:
            self.sums[k] = self.mins[k] = self.values[lo]
            return
        mid = (lo + hi) // 2
        self._build(2 * k, lo, mid)
        self._build(2 * k + 1, mid + 1, hi)
        self._pull(k)

    def _update(self, k, lo, hi, i, value):
        if lo == hi:
            self.sums[k] = self.mins[k] = value
            return
        mid = (lo + hi) // 2
        if i <= mid:
            self._update(2 * k, lo, mid, i, value)
        else:
            self._update(2 * k + 1, mid + 1, hi, i, value)
        self._pull(k)

    def _query(self, k, lo, hi, l, r):
        """(sum, min) of [l, r] ∩ [lo, hi]; the caller guarantees the intersection is non-empty."""
        if l <= lo and hi <= r:
            return self.sums[k], self.mins[k]
        mid = (lo + hi) // 2
        if r <= mid:
            return self._query(2 * k, lo, mid, l, r)
        if l > mid:
            return self._query(2 * k + 1, mid + 1, hi, l, r)
        s1, m1 = self._query(2 * k, lo, mid, l, r)
        s2, m2 = self._query(2 * k + 1, mid + 1, hi, l, r)
        return s1 + s2, min(m1, m2)

    def update(self, i, value):
        """Point ASSIGNMENT a[i] = value (not an increment)."""
        _check_index(i, self.n)
        self.values[i] = value
        self._update(1, 0, self.n - 1, i, value)

    def range_sum(self, l, r):
        _check_range(l, r, self.n)
        return self._query(1, 0, self.n - 1, l, r)[0]

    def range_min(self, l, r):
        _check_range(l, r, self.n)
        return self._query(1, 0, self.n - 1, l, r)[1]

    def get(self, i):
        _check_index(i, self.n)
        return self.values[i]

    def size(self):
        return self.n

    def to_list(self):
        return list(self.values)


class RefFenwickTree:
    """Binary indexed tree for prefix sums, 1-based internally.

    tree[i] holds the sum of a[i - lowbit(i) + 1 .. i] (1-based), lowbit(i) = i & -i.
    Built in O(n) by pushing each partial sum to its parent i + lowbit(i).
    A copy of the plain values is kept so that get() and update() (assignment)
    are O(1) + one add().
    """

    def __init__(self, values):
        self.n = len(values)
        self.values = list(values)
        self.tree = [0] + list(values)
        for i in range(1, self.n + 1):
            j = i + (i & -i)
            if j <= self.n:
                self.tree[j] += self.tree[i]

    def add(self, i, delta):
        """a[i] += delta (0-based i)."""
        _check_index(i, self.n)
        self.values[i] += delta
        i += 1
        while i <= self.n:
            self.tree[i] += delta
            i += i & -i

    def update(self, i, value):
        """Point ASSIGNMENT a[i] = value, done as add(i, value - a[i])."""
        _check_index(i, self.n)
        self.add(i, value - self.values[i])

    def prefix_sum(self, i):
        """a[0] + ... + a[i], inclusive, 0 <= i < n."""
        _check_index(i, self.n)
        return self._prefix(i + 1)

    def _prefix(self, count):
        total = 0
        while count > 0:
            total += self.tree[count]
            count -= count & -count
        return total

    def range_sum(self, l, r):
        _check_range(l, r, self.n)
        return self._prefix(r + 1) - self._prefix(l)

    def get(self, i):
        _check_index(i, self.n)
        return self.values[i]

    def size(self):
        return self.n

    def to_list(self):
        return list(self.values)


# ==========================================================================
# string: builder + helper functions
# ==========================================================================
class RefStringBuilder:
    """Mutable character buffer. Capacity starts at 16; when ``length + k`` would
    exceed it, capacity doubles (repeatedly) until it fits. Never shrinks, and
    ``clear`` keeps the capacity."""

    INITIAL_CAPACITY = 16

    def __init__(self):
        self.chars = []
        self.cap = self.INITIAL_CAPACITY

    def _reserve(self, extra):
        while len(self.chars) + extra > self.cap:
            self.cap *= 2

    def append(self, s):
        self._reserve(len(s))
        self.chars.extend(s)

    def insert(self, i, s):
        if not 0 <= i <= len(self.chars):
            raise IndexError(i)
        self._reserve(len(s))
        self.chars[i:i] = list(s)

    def delete(self, start, end):
        """Remove characters [start, end) (half-open); 0 <= start <= end <= length."""
        if not 0 <= start <= end <= len(self.chars):
            raise IndexError((start, end))
        del self.chars[start:end]

    def char_at(self, i):
        _check_index(i, len(self.chars))
        return self.chars[i]

    def reverse(self):
        self.chars.reverse()

    def clear(self):
        self.chars = []

    def length(self):
        return len(self.chars)

    def capacity(self):
        return self.cap

    def to_string(self):
        return "".join(self.chars)


def reverse_words(s):
    """Words are maximal runs of non-space characters (space = ' ' only). Output: the
    words in reverse order joined by single spaces; no leading/trailing spaces."""
    return " ".join(reversed([w for w in s.split(" ") if w]))


def is_anagram(a, b):
    """Same multiset of characters. Case-sensitive; spaces and punctuation count."""
    return sorted(a) == sorted(b)


def rle_encode(s):
    """'aaabcc' -> '3a1b2c'. Every run writes its decimal count then the character,
    counts of 1 included. A digit in the input is an error (decoding would be ambiguous)."""
    if any(ch.isdigit() for ch in s):
        raise ValueError("digits cannot be run-length encoded")
    out, i = [], 0
    while i < len(s):
        j = i
        while j < len(s) and s[j] == s[i]:
            j += 1
        out.append(f"{j - i}{s[i]}")
        i = j
    return "".join(out)


def rle_decode(s):
    """Inverse of rle_encode. Grammar: ( [1-9][0-9]* non-digit )*. Anything else
    (missing count, count 0 or with a leading zero, trailing digits) is an error.
    Adjacent runs of the same character are allowed ('2a1a' -> 'aaa')."""
    out, i = [], 0
    while i < len(s):
        if not s[i].isdigit() or s[i] == "0":
            raise ValueError("expected a count starting with 1-9")
        j = i
        while j < len(s) and s[j].isdigit():
            j += 1
        if j == len(s):
            raise ValueError("count without a character")
        out.append(s[j] * int(s[i:j]))
        i = j + 1
    return "".join(out)


def longest_common_prefix(strings):
    """Longest string that prefixes every element; '' for an empty list."""
    if not strings:
        return ""
    prefix = strings[0]
    for s in strings[1:]:
        k = 0
        while k < len(prefix) and k < len(s) and prefix[k] == s[k]:
            k += 1
        prefix = prefix[:k]
    return prefix


# ==========================================================================
# matrix
# ==========================================================================
def check_matrix(rows):
    """A matrix is [] (0 x 0) or a non-empty list of non-empty rows of equal length.
    [[]] and ragged rows are errors. Returns (row_count, column_count)."""
    if not rows:
        return 0, 0
    width = len(rows[0])
    if width == 0 or any(len(r) != width for r in rows):
        raise ValueError("not a rectangular matrix")
    return len(rows), width


def matrix_add(a, b):
    if check_matrix(a) != check_matrix(b):
        raise ValueError("shape mismatch")
    return [[x + y for x, y in zip(ra, rb)] for ra, rb in zip(a, b)]


def matrix_multiply(a, b):
    """(m x k) times (k x n) -> (m x n); [] x [] -> []."""
    (m, k), (k2, n) = check_matrix(a), check_matrix(b)
    if k != k2:
        raise ValueError("inner dimensions differ")
    return [[sum(a[i][t] * b[t][j] for t in range(k)) for j in range(n)] for i in range(m)]


def matrix_transpose(a):
    m, n = check_matrix(a)
    return [[a[i][j] for i in range(m)] for j in range(n)]


def matrix_rotate_clockwise(a):
    """New matrix rotated 90 degrees clockwise: (m x n) -> (n x m), out[j][m-1-i] = a[i][j]."""
    m, n = check_matrix(a)
    return [[a[m - 1 - i][j] for i in range(m)] for j in range(n)]


def matrix_spiral_order(a):
    """Clockwise from the top-left: top row, right column, bottom row reversed, left column up, repeat."""
    m, n = check_matrix(a)
    out = []
    top, bottom, left, right = 0, m - 1, 0, n - 1
    while top <= bottom and left <= right:
        out.extend(a[top][j] for j in range(left, right + 1))
        out.extend(a[i][right] for i in range(top + 1, bottom + 1))
        if top < bottom:  # a single remaining row must not be walked twice
            out.extend(a[bottom][j] for j in range(right - 1, left - 1, -1))
        if left < right:  # same for a single remaining column
            out.extend(a[i][left] for i in range(bottom - 1, top, -1))
        top, bottom, left, right = top + 1, bottom - 1, left + 1, right - 1
    return out


def matrix_search_sorted(a, target):
    """Staircase search in a matrix whose rows and columns are both ascending.

    Start at the top-right corner; equal -> found, larger -> move left, smaller
    -> move down. Returns the FIRST [row, col] this walk meets (the canonical
    answer when the target occurs several times) or [-1, -1].
    """
    m, n = check_matrix(a)
    i, j = 0, n - 1
    while i < m and j >= 0:
        if a[i][j] == target:
            return [i, j]
        if a[i][j] > target:
            j -= 1
        else:
            i += 1
    return [-1, -1]


def function_case(fn, inputs, **fields):
    """A function-style case: the named input fields plus ``expected`` (or "error")."""
    case = dict(fields)
    try:
        case["expected"] = fn(*inputs)
    except _EXPECTED_FAILURES:
        case["expected"] = ERROR
    return case


# ==========================================================================
# Fixture cases
# ==========================================================================
def _ins(*xs):
    return [["insert", x] for x in xs]


def _push_back(*xs):
    return [["push_back", x] for x in xs]


def doubly_cases():
    f = RefDoublyLinkedList
    return [
        script_case("empty list errors", f, [
            ["size"], ["pop_front"], ["pop_back"], ["peek_front"], ["peek_back"], ["get", 0], ["remove_at", 0],
            ["insert", 1, 5], ["find", 1], ["remove", 1], ["to_list"], ["to_list_reverse"]]),
        script_case("push both ends and walk backwards", f, [
            ["push_back", 2], ["push_front", 1], ["push_back", 3], ["to_list"], ["to_list_reverse"],
            ["peek_front"], ["peek_back"], ["size"]]),
        # Past bug class: popping the last node must clear BOTH head and tail.
        script_case("pop from both ends until empty", f, _push_back(1, 2, 3) + [
            ["pop_back"], ["pop_front"], ["pop_back"], ["size"], ["pop_front"], ["pop_back"], ["to_list_reverse"],
            ["push_front", 4], ["to_list"], ["to_list_reverse"], ["peek_back"]]),
        script_case("insert and remove_at by index", f, [
            ["insert", 0, 10], ["insert", 1, 30], ["insert", 1, 20], ["insert", 3, 40], ["insert", 5, 99],
            ["insert", -1, 99], ["to_list"], ["get", 0], ["get", 3], ["get", 4], ["get", -1], ["remove_at", 1],
            ["remove_at", 2], ["to_list"], ["to_list_reverse"], ["remove_at", 2], ["remove_at", -1],
            ["remove_at", 0], ["remove_at", 0], ["size"], ["to_list_reverse"]]),
        script_case("find, remove first occurrence, reverse keeps both directions", f, _push_back(5, 7, 5, 9) + [
            ["find", 5], ["find", 9], ["find", 42], ["remove", 5], ["remove", 42], ["to_list"], ["reverse"],
            ["to_list"], ["to_list_reverse"], ["peek_front"], ["peek_back"], ["push_back", 1], ["push_front", 0],
            ["to_list"], ["to_list_reverse"], ["remove", 1], ["to_list_reverse"]]),
        script_case("get walks from the nearer end", f, _push_back(*range(10)) + [["get", i] for i in range(10)] + [
            ["remove_at", 7], ["get", 7], ["insert", 8, 77], ["get", 8], ["to_list"], ["to_list_reverse"]]),
        script_case("reverse of empty and single", f, [
            ["reverse"], ["to_list"], ["push_back", 1], ["reverse"], ["to_list"], ["to_list_reverse"],
            ["peek_front"], ["peek_back"]]),
    ]


def circular_cases():
    f = RefCircularLinkedList
    return [
        script_case("empty list", f, [
            ["size"], ["pop_front"], ["peek_front"], ["peek_back"], ["to_list"], ["cycle", 3], ["rotate", 2],
            ["find", 1], ["remove", 1], ["josephus", 2], ["size"]]),
        script_case("push both ends and walk past the tail", f, [
            ["push_back", 2], ["push_front", 1], ["push_back", 3], ["to_list"], ["cycle", 7], ["cycle", 0],
            ["peek_front"], ["peek_back"], ["size"]]),
        script_case("single node points to itself", f, [
            ["push_back", 5], ["cycle", 3], ["peek_front"], ["peek_back"], ["pop_front"], ["size"], ["to_list"],
            ["cycle", 2], ["push_front", 6], ["peek_front"], ["peek_back"], ["cycle", 2]]),
        script_case("rotate moves the head forward", f, _push_back(1, 2, 3, 4, 5) + [
            ["rotate", 2], ["to_list"], ["peek_front"], ["peek_back"], ["rotate", 0], ["to_list"],
            ["rotate", 13], ["to_list"], ["rotate", -1], ["push_back", 6], ["push_front", 0], ["to_list"]]),
        # Past bug class: removing the tail node must move the tail pointer back.
        script_case("remove head, tail and middle", f, _push_back(1, 2, 3, 4, 5) + [
            ["remove", 1], ["to_list"], ["remove", 5], ["peek_back"], ["push_back", 6], ["to_list"], ["remove", 3],
            ["remove", 9], ["find", 6], ["find", 3], ["to_list"], ["cycle", 5], ["pop_front"], ["pop_front"],
            ["pop_front"], ["pop_front"], ["size"], ["push_back", 7], ["cycle", 2]]),
        script_case("remove first occurrence of a duplicate", f, _push_back(4, 8, 4, 8) + [
            ["remove", 8], ["to_list"], ["find", 8], ["remove", 4], ["to_list"], ["peek_back"]]),
        script_case("josephus with n = 7, k = 3", f, _push_back(*range(1, 8)) + [
            ["josephus", 3], ["size"], ["to_list"], ["peek_front"]]),
        script_case("josephus k = 1 after a rotation and k = 0 error", f, _push_back(1, 2, 3, 4) + [
            ["rotate", 1], ["josephus", 0], ["josephus", 1], ["size"], ["push_back", 9], ["josephus", 5]]),
        script_case("josephus k larger than the list", f, _push_back(10, 20, 30) + [
            ["josephus", 5], ["cycle", -1]]),
    ]


def deque_cases():
    f = RefDeque
    return [
        script_case("empty deque", f, [
            ["is_empty"], ["size"], ["capacity"], ["pop_front"], ["pop_back"], ["peek_front"], ["peek_back"],
            ["get", 0], ["to_list"]]),
        # Past bug class: push_front on head == 0 must wrap to capacity - 1, not -1.
        script_case("push_front wraps below index 0", f, [
            ["push_front", 1], ["push_front", 2], ["push_back", 3], ["to_list"], ["peek_front"], ["peek_back"],
            ["get", 0], ["get", 2], ["get", 3], ["get", -1], ["capacity"]]),
        # Past bug class: growing a wrapped buffer must unroll it in logical order.
        script_case("grow while wrapped keeps order", f, _push_back(1, 2, 3) + [
            ["pop_front"], ["pop_front"], ["push_back", 4], ["push_back", 5], ["push_front", 0], ["capacity"],
            ["to_list"], ["push_front", -1], ["capacity"], ["to_list"], ["push_back", 6], ["push_back", 7],
            ["push_back", 8], ["capacity"], ["push_back", 9], ["capacity"], ["to_list"], ["pop_back"],
            ["pop_front"], ["size"], ["get", 3]]),
        script_case("use both ends as stacks", f, [
            ["push_back", 1], ["push_back", 2], ["pop_back"], ["push_front", 3], ["pop_front"], ["pop_back"],
            ["is_empty"], ["pop_back"], ["pop_front"], ["push_back", 4], ["peek_front"], ["peek_back"]]),
        script_case("alternate ends many times", f,
                    [["push_front", i] if i % 2 == 0 else ["push_back", i] for i in range(10)] + [
                        ["to_list"], ["capacity"], ["get", 5], ["pop_front"], ["pop_back"], ["pop_front"],
                        ["pop_back"], ["to_list"], ["size"], ["capacity"]]),
        script_case("capacity never shrinks", f, _push_back(*range(5)) + [
            ["pop_back"] for _ in range(5)] + [["capacity"], ["is_empty"], ["push_front", 1], ["to_list"]]),
    ]


def hashtable_scripts():
    """The same scripts run against both tables; only capacity can differ."""
    return [
        ("empty table", [
            ["size"], ["is_empty"], ["capacity"], ["get", 1], ["contains", 1], ["remove", 1], ["keys"], ["items"]]),
        ("put, update and get", [
            ["put", 1, 100], ["put", 2, 200], ["put", 1, 111], ["get", 1], ["get", 2], ["get", 3], ["size"],
            ["is_empty"], ["items"]]),
        # 1, 9, 17 and -7 all land in bucket 1 of 8: one chain / one probe cluster.
        # Past bug class: removing 9 by emptying its slot would make 17 unreachable.
        ("colliding keys", [
            ["put", 1, 10], ["put", 9, 90], ["put", 17, 170], ["put", -7, -70], ["get", 1], ["get", 9],
            ["get", 17], ["get", -7], ["contains", 25], ["remove", 9], ["get", 17], ["get", -7], ["contains", 9],
            ["remove", 9], ["put", 9, 99], ["get", 9], ["keys"], ["size"], ["capacity"]]),
        ("negative keys use floored modulo", [
            ["put", -1, 1], ["put", 7, 7], ["put", -8, 8], ["put", 0, 0], ["get", -1], ["get", 7], ["get", -8],
            ["get", 0], ["remove", -1], ["get", 7], ["contains", -1], ["items"]]),
        ("grows when the load factor would pass 3/4",
         [["put", k, k * k] for k in range(6)] + [["capacity"], ["put", 6, 36], ["capacity"]]
         + [["put", k, k * k] for k in range(7, 12)] + [["capacity"], ["put", 12, 144], ["capacity"], ["size"],
                                                        ["get", 12], ["get", 5], ["keys"]]),
        ("updating an existing key never grows", [["put", k, k] for k in range(6)] + [
            ["put", 0, 100], ["put", 5, 500], ["capacity"], ["size"], ["items"]]),
        # Probing: 6 removals leave 6 tombstones; the next new key triggers a
        # rebuild at the SAME capacity because only 0 live keys remain.
        ("churn: remove everything then refill", [["put", k, k] for k in range(1, 7)]
         + [["remove", k] for k in range(1, 7)] + [["size"], ["capacity"]]
         + [["put", k, k] for k in range(11, 17)] + [["capacity"], ["size"], ["keys"]]),
        # Past bug class: if tombstones were ignored by the load factor, every slot
        # could end up a tombstone and a miss would probe forever.
        ("tombstones count toward the load factor", [["put", k, k] for k in range(6)]
         + [["remove", k] for k in range(6)] + [["put", 6, 6], ["put", 7, 7], ["remove", 6], ["remove", 7],
                                                ["contains", 100], ["get", 100], ["capacity"], ["put", 3, 33],
                                                ["get", 3], ["size"], ["items"]]),
        ("removing frees a key for reinsertion", [
            ["put", 4, 1], ["remove", 4], ["remove", 4], ["contains", 4], ["put", 4, 2], ["get", 4], ["size"],
            ["put", 12, 3], ["remove", 4], ["get", 12], ["put", 4, 5], ["items"]]),
    ]


def hashtable_cases():
    return {
        "chaining": [script_case(n, RefChainingHashTable, ops) for n, ops in hashtable_scripts()],
        "linearprobing": [script_case(n, RefLinearProbingHashTable, ops) for n, ops in hashtable_scripts()],
    }


def heap_scripts():
    return [
        ("empty heap", [["is_empty"], ["size"], ["pop"], ["peek"], ["drain"]]),
        ("push and pop with duplicates and negatives", [
            ["push", 5], ["push", 3], ["push", 8], ["push", 3], ["push", -1], ["push", 0], ["peek"], ["size"],
            ["pop"], ["pop"], ["pop"], ["pop"], ["drain"], ["is_empty"], ["pop"]]),
        ("heapify bottom-up then push", [
            ["heapify", [9, 4, 7, 1, -2, 6, 5, 4]], ["size"], ["peek"], ["push", 3], ["push", 10], ["drain"],
            ["size"]]),
        ("heapify replaces the contents", [
            ["push", 100], ["heapify", [2, 1]], ["size"], ["drain"], ["heapify", []], ["peek"],
            ["heapify", [42]], ["pop"], ["pop"]]),
        ("interleaved push and pop", [
            ["push", 10], ["push", 4], ["pop"], ["push", 7], ["push", 1], ["pop"], ["push", 12], ["pop"],
            ["pop"], ["pop"], ["pop"]]),
        ("sorted and reverse sorted input", [["push", x] for x in range(10, 0, -1)] + [["drain"]]
         + [["push", x] for x in range(1, 8)] + [["peek"], ["drain"]]),
    ]


def priority_queue_cases():
    f = RefPriorityQueue
    return [
        script_case("empty queue", f, [["is_empty"], ["size"], ["pop"], ["peek"], ["drain"]]),
        script_case("lower priority number comes out first", f, [
            ["push", 3, "c"], ["push", 1, "a"], ["push", 2, "b"], ["peek"], ["size"], ["pop"], ["pop"], ["pop"],
            ["is_empty"], ["pop"]]),
        script_case("equal priorities come out in insertion order", f, [
            ["push", 5, "first"], ["push", 1, "urgent"], ["push", 5, "second"], ["push", 5, "third"],
            ["push", 1, "urgent too"], ["push", 0, "now"], ["drain"]]),
        script_case("FIFO order survives interleaved pops", f, [
            ["push", 2, "a"], ["push", 2, "b"], ["pop"], ["push", 2, "c"], ["push", 1, "x"], ["pop"], ["pop"],
            ["push", 2, "d"], ["peek"], ["drain"]]),
        # Past bug class: a plain heap (no sequence number) scrambles equal priorities.
        script_case("ten equal priorities", f, [["push", 1, f"job{i}"] for i in range(10)]
                    + [["push", 0, "boss"], ["push", 1, "job10"], ["pop"], ["pop"], ["drain"]]),
        script_case("negative priorities", f, [
            ["push", 0, "zero"], ["push", -5, "minus five"], ["push", -5, "minus five again"], ["push", 3, "three"],
            ["drain"]]),
    ]


def heap_cases():
    return {
        "minheap": [script_case(n, RefMinHeap, ops) for n, ops in heap_scripts()],
        "maxheap": [script_case(n, RefMaxHeap, ops) for n, ops in heap_scripts()],
        "priorityqueue": priority_queue_cases(),
    }


_TRAVERSALS = [["size"], ["height"], ["preorder"], ["preorder_iterative"], ["inorder"], ["inorder_iterative"],
               ["postorder"], ["postorder_iterative"], ["level_order"], ["to_level_order"]]


def binarytree_cases():
    f = RefBinaryTree
    trees = [
        ("empty tree", [], [["lca", 1, 2], ["mirror"], ["to_level_order"]]),
        ("single node", [7], [["lca", 7, 7], ["lca", 7, 8], ["mirror"], ["to_level_order"]]),
        ("complete tree", [1, 2, 3, 4, 5, 6, 7], [
            ["lca", 4, 5], ["lca", 4, 6], ["lca", 2, 4], ["lca", 5, 2], ["lca", 7, 7], ["lca", 4, 99],
            ["mirror"], ["to_level_order"], ["preorder"], ["inorder"], ["level_order"]]),
        ("sparse tree with nulls", [1, None, 2, 3], [["lca", 3, 1], ["mirror"], ["to_level_order"],
                                                      ["inorder_iterative"], ["postorder_iterative"]]),
        ("left-skewed chain", [1, 2, None, 3, None, 4], [["lca", 4, 3], ["lca", 4, 1], ["mirror"],
                                                          ["to_level_order"]]),
        ("negatives and zero", [0, -3, 9, -10, None, 5], [["lca", -10, 5], ["lca", -10, -3], ["mirror"],
                                                           ["level_order"]]),
        ("duplicate values", [2, 2, 2, None, 2, 2], []),
        ("trailing nulls are trimmed", [1, 2, 3, None, None, None, None], []),
        ("classic lowest common ancestor tree", [3, 5, 1, 6, 2, 0, 8, None, None, 7, 4], [
            ["lca", 5, 1], ["lca", 5, 4], ["lca", 7, 4], ["lca", 6, 4], ["lca", 7, 8], ["lca", 0, 8],
            ["lca", 4, 5], ["lca", 10, 3]]),
        ("mirror twice restores the tree", [1, 2, 3, None, 4, 5], [
            ["mirror"], ["to_level_order"], ["preorder_iterative"], ["mirror"], ["to_level_order"]]),
    ]
    cases = [script_case(n, f, _TRAVERSALS + extra, args=[lo]) for n, lo, extra in trees]
    from_level_order = [
        function_case(lambda lo: RefBinaryTree(lo).to_level_order(), [lo], level_order=lo) for lo in [
            [], [None], [None, None], [None, 1], [1], [1, None, None], [1, None, None, 5], [1, None, None, None],
            [1, 2, 3, None, None, None, None], [1, None, 2, None, 3], [1, 2], [1, 2, None, 3],
            [5, 4, 8, 11, None, 13, 4, 7, 2, None, None, None, 1], [1, 2, 3, 4, 5, 6, 7, 8],
            [1, None, 2, None, None, 3]]]
    return {"cases": cases, "from_level_order": from_level_order}


def avl_cases():
    f = RefAvlTree
    shape = [["preorder"], ["height"], ["validate"]]
    return [
        script_case("empty tree", f, [
            ["size"], ["height"], ["min"], ["max"], ["inorder"], ["preorder"], ["contains", 1], ["remove", 1],
            ["validate"]]),
        script_case("insert right-right: single left rotation", f, _ins(1, 2, 3) + shape),
        script_case("insert left-left: single right rotation", f, _ins(3, 2, 1) + shape),
        script_case("insert left-right: double rotation", f, _ins(3, 1, 2) + shape),
        script_case("insert right-left: double rotation", f, _ins(1, 3, 2) + shape),
        script_case("duplicates are rejected", f, _ins(5, 5, 3, 3) + [["size"], ["inorder"]] + shape),
        script_case("sorted inserts 1..15 give a perfect tree", f, _ins(*range(1, 16)) + shape + [
            ["min"], ["max"], ["size"]]),
        script_case("sorted inserts 1..100 stay logarithmic", f, _ins(*range(1, 101)) + [
            ["height"], ["size"], ["validate"], ["min"], ["max"], ["contains", 64], ["contains", 101]]),
        script_case("descending inserts and a zig-zag", f, _ins(50, 40, 30, 20, 10, 25, 35, 27, 26) + shape + [
            ["inorder"]]),
        script_case("remove right-right: rotate left", f, _ins(2, 1, 3, 4) + [["remove", 1]] + shape),
        script_case("remove left-left: rotate right", f, _ins(3, 2, 4, 1) + [["remove", 4]] + shape),
        script_case("remove right-left: double rotation", f, _ins(2, 1, 4, 3) + [["remove", 1]] + shape),
        script_case("remove left-right: double rotation", f, _ins(3, 1, 4, 2) + [["remove", 4]] + shape),
        # Past bug class: a perfectly balanced child needs a SINGLE rotation; a
        # double rotation here leaves the tree unbalanced.
        script_case("remove with a balanced right child: single rotation", f, _ins(2, 1, 4, 3, 5) + [
            ["remove", 1]] + shape),
        script_case("remove with a balanced left child: single rotation", f, _ins(4, 2, 5, 1, 3) + [
            ["remove", 5]] + shape),
        script_case("remove a node with two children uses the successor", f, _ins(50, 30, 70, 20, 40, 60, 80) + [
            ["remove", 50]] + shape + [["remove", 30], ["preorder"], ["remove", 99], ["size"]]),
        script_case("rebalancing cascades up after a removal", f, _ins(5, 3, 8, 2, 4, 7, 10, 1, 6, 9, 11, 12) + [
            ["preorder"], ["remove", 4], ["preorder"], ["height"], ["validate"]]),
        script_case("remove down to empty", f, _ins(2, 1, 3) + [
            ["remove", 2], ["preorder"], ["remove", 3], ["preorder"], ["remove", 1], ["preorder"], ["size"],
            ["height"], ["min"], ["insert", 9], ["preorder"]]),
        script_case("mixed inserts and removals", f, _ins(40, 20, 60, 10, 30, 50, 70, 5, 15, 25, 35, 45, 55, 65,
                                                         75, 1) + [
            ["remove", 70], ["preorder"], ["remove", 75], ["preorder"], ["remove", 40], ["preorder"],
            ["remove", 65], ["preorder"], ["insert", 22], ["insert", 23], ["preorder"], ["remove", 10],
            ["remove", 5], ["preorder"], ["inorder"], ["height"], ["size"], ["validate"]]),
    ]


def redblack_cases():
    f = RefRedBlackTree
    shape = [["preorder_colors"], ["black_height"], ["validate"]]
    return [
        script_case("empty tree", f, [
            ["size"], ["height"], ["black_height"], ["min"], ["max"], ["inorder"], ["preorder_colors"],
            ["contains", 1], ["remove", 1], ["validate"]]),
        script_case("first insert colours the root black", f, _ins(10) + shape + [["height"]]),
        script_case("insert with a red uncle recolours", f, _ins(10, 5, 15, 1) + shape),
        script_case("insert with a red uncle, mirror", f, _ins(10, 5, 15, 20) + shape),
        script_case("insert with a black uncle in a line: one rotation", f, _ins(1, 2, 3) + shape),
        script_case("insert with a black uncle in a line, mirror", f, _ins(3, 2, 1) + shape),
        script_case("insert with a black uncle in a triangle: two rotations", f, _ins(3, 1, 2) + shape),
        script_case("insert with a black uncle in a triangle, mirror", f, _ins(1, 3, 2) + shape),
        script_case("duplicates are rejected", f, _ins(5, 5) + [["size"]] + shape),
        script_case("sorted inserts 1..10", f, _ins(*range(1, 11)) + shape + [["height"], ["inorder"]]),
        script_case("sorted inserts 1..100", f, _ins(*range(1, 101)) + [
            ["height"], ["black_height"], ["size"], ["validate"], ["min"], ["max"]]),
        script_case("descending inserts 10..1", f, _ins(*range(10, 0, -1)) + shape + [["height"]]),
        script_case("delete a red leaf needs no fix-up", f, _ins(10, 5, 15, 1) + [["remove", 1]] + shape),
        script_case("delete a black node with one red child", f, _ins(10, 5, 15, 1) + [["remove", 5]] + shape),
        script_case("delete with two children uses the successor", f, _ins(10, 5, 15, 12, 20) + [
            ["remove", 10]] + shape + [["remove", 10], ["size"]]),
        script_case("delete case 2: black sibling with black children", f, _ins(10, 5, 15, 1) + [
            ["remove", 1], ["remove", 5]] + shape),
        script_case("delete case 2, mirror", f, _ins(10, 5, 15, 20) + [["remove", 20], ["remove", 15]] + shape),
        script_case("delete case 4: far nephew red", f, _ins(2, 1, 3, 4) + [["remove", 1]] + shape),
        script_case("delete case 4, mirror", f, _ins(3, 2, 4, 1) + [["remove", 4]] + shape),
        script_case("delete case 3 then 4: near nephew red", f, _ins(2, 1, 4, 3) + [["remove", 1]] + shape),
        script_case("delete case 3 then 4, mirror", f, _ins(3, 1, 4, 2) + [["remove", 4]] + shape),
        script_case("delete case 1: red sibling", f, _ins(*range(1, 7)) + [["preorder_colors"], ["remove", 1]]
                    + shape),
        script_case("delete case 1, mirror", f, _ins(*range(6, 0, -1)) + [["preorder_colors"], ["remove", 6]]
                    + shape),
        script_case("delete down to empty", f, _ins(*range(1, 8)) + [
            x for v in (4, 1, 7, 2, 6, 3, 5) for x in (["remove", v], ["preorder_colors"])] + [
            ["size"], ["black_height"], ["min"], ["validate"]]),
        script_case("mixed inserts and removals", f, _ins(40, 20, 60, 10, 30, 50, 70, 5, 15, 25, 35, 45, 55, 65,
                                                         75, 1) + [
            ["remove", 70], ["preorder_colors"], ["remove", 75], ["preorder_colors"], ["remove", 40],
            ["preorder_colors"], ["remove", 65], ["preorder_colors"], ["insert", 22], ["insert", 23],
            ["preorder_colors"], ["remove", 10], ["remove", 5], ["preorder_colors"], ["inorder"], ["height"],
            ["black_height"], ["size"], ["validate"]]),
    ]


def trie_cases():
    f = RefTrie
    return {"cases": [
        script_case("empty trie", f, [
            ["size"], ["search", ""], ["starts_with", ""], ["count_prefix", ""], ["autocomplete", ""],
            ["delete", "a"], ["delete", ""], ["node_count"]]),
        script_case("insert, search and prefixes", f, [
            ["insert", "car"], ["insert", "cart"], ["insert", "care"], ["insert", "cat"], ["insert", "car"],
            ["size"], ["search", "car"], ["search", "ca"], ["search", "cars"], ["starts_with", "ca"],
            ["starts_with", "cb"], ["starts_with", "carts"], ["count_prefix", "car"], ["count_prefix", "ca"],
            ["count_prefix", ""], ["count_prefix", "x"], ["autocomplete", "car"], ["autocomplete", ""],
            ["autocomplete", "dog"], ["node_count"]]),
        # Past bug class: delete that only clears the end-of-word flag leaves dead
        # branches, so starts_with keeps answering true for deleted words.
        script_case("delete prunes nodes that no longer lead to a word", f, [
            ["insert", "apple"], ["insert", "app"], ["insert", "apply"], ["insert", "bat"], ["node_count"],
            ["delete", "apple"], ["search", "apple"], ["search", "app"], ["starts_with", "appl"], ["node_count"],
            ["delete", "apply"], ["starts_with", "appl"], ["node_count"], ["delete", "app"],
            ["starts_with", "a"], ["node_count"], ["delete", "app"], ["size"], ["autocomplete", ""]]),
        script_case("deleting a prefix word keeps the longer words", f, [
            ["insert", "an"], ["insert", "ant"], ["insert", "anthem"], ["node_count"], ["delete", "an"],
            ["search", "an"], ["starts_with", "an"], ["autocomplete", "an"], ["node_count"], ["count_prefix", "an"]]),
        script_case("the empty string is a word", f, [
            ["insert", ""], ["size"], ["search", ""], ["starts_with", ""], ["autocomplete", ""], ["insert", "a"],
            ["autocomplete", ""], ["delete", ""], ["search", ""], ["starts_with", ""], ["node_count"],
            ["delete", "a"], ["node_count"], ["starts_with", ""], ["size"]]),
        script_case("autocomplete is sorted", f, [
            ["insert", w] for w in ("banana", "band", "ban", "bandana", "bandit", "can", "b", "Band")] + [
            ["autocomplete", "ban"], ["autocomplete", "b"], ["autocomplete", "B"], ["autocomplete", ""],
            ["count_prefix", "band"], ["search", "Band"], ["search", "band"]]),
        script_case("delete misses do not change the trie", f, [
            ["insert", "hello"], ["delete", "hell"], ["delete", "helloo"], ["delete", "help"], ["delete", ""],
            ["search", "hello"], ["node_count"], ["size"]]),
    ]}


def graph_cases():
    """Each case runs against BOTH representations; the generator checks they agree."""
    scripts = [
        ("no vertices", 0, False, [
            ["vertex_count"], ["edge_count"], ["edges"], ["has_edge", 0, 0], ["neighbors", 0], ["add_edge", 0, 1]]),
        ("undirected basics", 5, False, [
            ["add_edge", 0, 1], ["add_edge", 0, 3], ["add_edge", 1, 3], ["add_edge", 3, 0], ["add_edge", 2, 2],
            ["add_edge", 0, 5], ["add_edge", -1, 0], ["has_edge", 1, 0], ["has_edge", 1, 2], ["has_edge", 0, 7],
            ["neighbors", 0], ["neighbors", 3], ["neighbors", 4], ["degree", 3], ["degree", 4], ["in_degree", 3],
            ["edges"], ["edge_count"], ["vertex_count"]]),
        ("directed edges are one-way", 4, True, [
            ["add_edge", 0, 1], ["add_edge", 1, 0], ["add_edge", 2, 1], ["add_edge", 0, 2], ["add_edge", 0, 1],
            ["has_edge", 1, 2], ["has_edge", 2, 1], ["neighbors", 0], ["neighbors", 1], ["degree", 0],
            ["in_degree", 1], ["in_degree", 0], ["in_degree", 3], ["degree", 3], ["edges"], ["edge_count"]]),
        ("neighbors are sorted regardless of insertion order", 6, False, [
            ["add_edge", 0, 5], ["add_edge", 0, 2], ["add_edge", 4, 0], ["add_edge", 0, 1], ["neighbors", 0],
            ["neighbors", 4], ["edges"], ["degree", 0]]),
        ("remove undirected edges", 4, False, [
            ["add_edge", 0, 1], ["add_edge", 1, 2], ["add_edge", 2, 3], ["remove_edge", 1, 0], ["has_edge", 0, 1],
            ["has_edge", 1, 0], ["neighbors", 1], ["remove_edge", 0, 1], ["remove_edge", 0, 9], ["edge_count"],
            ["edges"], ["add_edge", 1, 0], ["edges"], ["degree", 1]]),
        ("remove directed edges", 3, True, [
            ["add_edge", 0, 1], ["add_edge", 1, 0], ["remove_edge", 0, 1], ["has_edge", 1, 0], ["has_edge", 0, 1],
            ["remove_edge", 0, 1], ["edges"], ["edge_count"], ["in_degree", 0], ["in_degree", 1]]),
    ]
    cases = []
    for name, n, directed, ops in scripts:
        case = script_case(name, RefAdjacencyListGraph, ops, args=[n, directed])
        other = run_script(RefAdjacencyMatrixGraph, ops, (n, directed))
        assert other == case["expected"], f"graph representations disagree on {name!r}"
        cases.append(case)
    return {"cases": cases}


def disjointset_cases():
    f = RefDisjointSet
    return {"cases": [
        script_case("zero elements", f, [["count"], ["groups"], ["find", 0]], args=[0]),
        script_case("singletons", f, [
            ["count"], ["find", 2], ["size_of", 3], ["connected", 0, 1], ["connected", 2, 2], ["groups"],
            ["find", 4], ["find", -1]], args=[4]),
        script_case("equal ranks: the first argument's root becomes the parent", f, [
            ["union", 0, 1], ["find", 1], ["union", 2, 3], ["find", 3], ["union", 3, 1], ["find", 0], ["find", 1],
            ["union", 4, 0], ["find", 4], ["union", 1, 3], ["count"], ["size_of", 0], ["size_of", 5],
            ["connected", 4, 3], ["connected", 4, 5], ["groups"]], args=[6]),
        script_case("lower rank root goes under the higher rank root", f, [
            ["union", 0, 1], ["union", 2, 0], ["find", 2], ["union", 3, 4], ["union", 4, 2], ["find", 1],
            ["find", 4], ["size_of", 2], ["count"], ["groups"]], args=[5]),
        script_case("self unions, repeats and bad indices", f, [
            ["union", 1, 1], ["union", 0, 2], ["union", 2, 0], ["count"], ["connected", 0, 2], ["union", 1, 5],
            ["connected", 0, 3], ["size_of", -1], ["count"]], args=[3]),
        script_case("path compression never changes the root", f, [
            ["union", 0, 1], ["union", 2, 3], ["union", 0, 2], ["union", 4, 5], ["union", 6, 7], ["union", 4, 6],
            ["find", 7], ["union", 0, 4], ["find", 7], ["find", 7], ["find", 3], ["size_of", 6], ["count"],
            ["groups"]], args=[8]),
        script_case("groups are sorted by smallest member", f, [
            ["union", 5, 2], ["union", 4, 0], ["union", 3, 5], ["groups"], ["find", 3], ["find", 0], ["count"]],
            args=[6]),
    ]}


def rangequery_cases():
    seg, fen = RefSegmentTree, RefFenwickTree
    return {
        "segmenttree": [
            script_case("empty array", seg, [
                ["size"], ["to_list"], ["range_sum", 0, 0], ["range_min", 0, 0], ["get", 0], ["update", 0, 1]],
                args=[[]]),
            script_case("single element", seg, [
                ["range_sum", 0, 0], ["range_min", 0, 0], ["update", 0, -3], ["range_sum", 0, 0], ["get", 0],
                ["range_sum", 0, 1]], args=[[5]]),
            script_case("sums and minimums over many ranges", seg, [
                ["range_sum", 0, 7], ["range_sum", 0, 0], ["range_sum", 7, 7], ["range_sum", 2, 5],
                ["range_sum", 1, 6], ["range_sum", 3, 3], ["range_min", 0, 7], ["range_min", 0, 3],
                ["range_min", 5, 7], ["range_min", 6, 6], ["range_sum", 3, 2], ["range_sum", -1, 2],
                ["range_sum", 0, 8], ["range_min", 4, 3]], args=[[2, -1, 3, 5, -4, 6, 0, 1]]),
            # Past bug class: update(i, v) is an assignment; adding v breaks repeated updates.
            script_case("point update is an assignment", seg, [
                ["range_sum", 0, 4], ["update", 2, 10], ["range_sum", 0, 4], ["range_sum", 2, 2], ["update", 2, 10],
                ["range_sum", 0, 4], ["update", 0, -5], ["range_min", 0, 4], ["range_min", 1, 4], ["get", 0],
                ["to_list"], ["update", 5, 1], ["update", -1, 1]], args=[[1, 2, 3, 4, 5]]),
            script_case("odd length", seg, [
                ["range_min", 0, 6], ["range_min", 0, 2], ["range_min", 4, 6], ["range_sum", 2, 4],
                ["range_sum", 0, 6], ["update", 3, 20], ["range_min", 0, 6], ["range_min", 2, 4], ["range_sum", 2, 4],
                ["size"]], args=[[7, 3, 9, 1, 8, 2, 6]]),
        ],
        "fenwicktree": [
            script_case("empty array", fen, [
                ["size"], ["to_list"], ["prefix_sum", 0], ["range_sum", 0, 0], ["get", 0], ["add", 0, 1],
                ["update", 0, 1]], args=[[]]),
            script_case("single element", fen, [
                ["prefix_sum", 0], ["add", 0, 4], ["get", 0], ["update", 0, -1], ["range_sum", 0, 0],
                ["prefix_sum", 1]], args=[[5]]),
            script_case("prefix and range sums", fen, [
                ["prefix_sum", 0], ["prefix_sum", 4], ["prefix_sum", 10], ["range_sum", 2, 6], ["range_sum", 0, 10],
                ["range_sum", 10, 10], ["prefix_sum", 11], ["prefix_sum", -1], ["range_sum", 5, 4]],
                args=[[3, 2, -1, 6, 5, 4, -3, 3, 7, 2, 3]]),
            script_case("add is an increment, update is an assignment", fen, [
                ["add", 2, 10], ["get", 2], ["range_sum", 0, 4], ["update", 2, 0], ["prefix_sum", 4],
                ["update", 2, 0], ["prefix_sum", 4], ["add", 0, -1], ["to_list"], ["add", 5, 1], ["get", 5]],
                args=[[1, 2, 3, 4, 5]]),
            script_case("power-of-two length", fen, [
                ["prefix_sum", 7], ["range_sum", 3, 6], ["add", 7, 5], ["prefix_sum", 7], ["prefix_sum", 6],
                ["add", 0, 2], ["range_sum", 0, 0], ["range_sum", 1, 7], ["size"]], args=[[1] * 8]),
            # Past bug: the delta (4 * 10^9) was computed in 32 bits, so every later sum was wrong.
            script_case("update by more than 32 bits", fen, [
                ["update", 0, 2_000_000_000], ["get", 0], ["prefix_sum", 0], ["range_sum", 0, 2],
                ["update", 0, -2_000_000_000], ["prefix_sum", 2]], args=[[-2_000_000_000, 1, 2_000_000_000]]),
        ],
    }


def string_cases():
    f = RefStringBuilder
    builder = [
        script_case("empty builder", f, [
            ["length"], ["capacity"], ["to_string"], ["char_at", 0], ["delete", 0, 0], ["delete", 0, 1],
            ["insert", 1, "x"], ["reverse"], ["to_string"]]),
        script_case("append, insert and delete", f, [
            ["append", "hello"], ["append", " world"], ["to_string"], ["length"], ["insert", 0, ">> "],
            ["insert", 14, "!"], ["to_string"], ["delete", 0, 3], ["to_string"], ["delete", 5, 11], ["to_string"],
            ["char_at", 5], ["char_at", 6], ["char_at", -1], ["delete", 3, 2], ["delete", 0, 7], ["length"]]),
        script_case("capacity doubles until the text fits", f, [
            ["append", "abcdefghijklmnop"], ["capacity"], ["append", "q"], ["capacity"], ["append", "x" * 40],
            ["capacity"], ["length"], ["clear"], ["length"], ["capacity"], ["to_string"], ["append", ""],
            ["to_string"]]),
        script_case("insert can trigger growth", f, [
            ["append", "0123456789"], ["insert", 5, "abcdefghij"], ["capacity"], ["to_string"], ["length"]]),
        script_case("reverse in place", f, [
            ["append", "stressed"], ["reverse"], ["to_string"], ["insert", 0, "!"], ["reverse"], ["to_string"],
            ["char_at", 0]]),
        script_case("empty inserts and inserts at the end", f, [
            ["append", "ab"], ["insert", 1, ""], ["insert", 2, "cd"], ["insert", 4, "e"], ["insert", 6, "z"],
            ["to_string"]]),
    ]
    return {
        "builder": builder,
        "reverse_words": [function_case(reverse_words, [s], s=s) for s in [
            "the sky is blue", "  hello world  ", "a good   example", "", "   ", "single", "Hello, World!"]],
        "is_anagram": [function_case(is_anagram, [a, b], a=a, b=b) for a, b in [
            ("listen", "silent"), ("rat", "car"), ("", ""), ("a", "A"), ("dormitory", "dirtyroom"),
            ("dormitory", "dirty room"), ("aab", "abb"), ("abc", "ab"), ("a b!", "!b a")]],
        "rle_encode": [function_case(rle_encode, [s], s=s) for s in [
            "", "a", "aaabcc", "a" * 12 + "b", "abcabc", "a1", "  !!", "AAaa"]],
        "rle_decode": [function_case(rle_decode, [s], s=s) for s in [
            "", "3a1b2c", "12a1b", "2a1a", "a", "3", "0a", "03a", "3a2", "2 2!", "10z"]],
        "longest_common_prefix": [function_case(longest_common_prefix, [ss], strings=ss) for ss in [
            ["flower", "flow", "flight"], ["dog", "racecar", "car"], [], ["alone"], ["", "abc"], ["same", "same"],
            ["prefix", "pre", "prefixes"], ["abc", "abd", "ab"], ["Abc", "abc"]]],
    }


def matrix_cases():
    a23 = [[1, 2, 3], [4, 5, 6]]
    a32 = [[7, 8], [9, 10], [11, 12]]
    a33 = [[1, 2, 3], [4, 5, 6], [7, 8, 9]]
    ragged = [[1, 2], [3]]
    sorted_grid = [[1, 4, 7, 11, 15], [2, 5, 8, 12, 19], [3, 6, 9, 16, 22], [10, 13, 14, 17, 24],
                   [18, 21, 23, 26, 30]]
    binary = lambda fn, pairs: [function_case(fn, [a, b], a=a, b=b) for a, b in pairs]  # noqa: E731
    unary = lambda fn, items: [function_case(fn, [a], a=a) for a in items]  # noqa: E731
    return {
        "add": binary(matrix_add, [
            ([[1, 2], [3, 4]], [[10, 20], [30, 40]]), ([[1, -2]], [[-1, 2]]), ([], []), (a23, a32), (a23, [[1]]),
            (ragged, ragged), ([[]], [[]]), ([], [[1]])]),
        "multiply": binary(matrix_multiply, [
            (a23, a32), ([[1, 2, 3]], [[4], [5], [6]]), ([[4], [5], [6]], [[1, 2, 3]]),
            ([[1, 0], [0, 1]], [[5, -6], [7, 8]]), ([[2, 3], [4, 5]], a33), ([], []), (a23, a23),
            (ragged, a23), ([[-1, 2], [3, -4]], [[0, 0], [0, 0]])]),
        "transpose": unary(matrix_transpose, [a23, [], [[5]], [[1, 2, 3, 4]], [[1], [2]], ragged, [[]]]),
        "rotate_clockwise": unary(matrix_rotate_clockwise, [a33, a23, [], [[5]], [[1], [2], [3]],
                                                            [[1, 2], [3, 4]], [[]], ragged]),
        "spiral_order": unary(matrix_spiral_order, [
            a33, [[1, 2, 3, 4], [5, 6, 7, 8], [9, 10, 11, 12]], [[1, 2, 3], [4, 5, 6], [7, 8, 9], [10, 11, 12]],
            [[1, 2, 3, 4]], [[1], [2], [3], [4]], [], [[5]], [[1, 2], [3, 4]], ragged,
            [[1, 2, 3, 4, 5], [6, 7, 8, 9, 10], [11, 12, 13, 14, 15], [16, 17, 18, 19, 20]]]),
        "search_sorted": [function_case(matrix_search_sorted, [a, t], a=a, target=t) for a, t in [
            (sorted_grid, 5), (sorted_grid, 20), (sorted_grid, 15), (sorted_grid, 18), (sorted_grid, 30),
            (sorted_grid, 1), (sorted_grid, 0), (sorted_grid, 31), ([], 1), ([[7]], 7),
            ([[1, 2, 2], [2, 2, 3]], 2), ([[1, 3, 5], [3, 5, 7], [5, 7, 9]], 7), ([[-5, -1], [0, 4]], 0),
            (ragged, 1)]],
    }


# ==========================================================================
# Entry point used by tools/generate_fixtures.py
# ==========================================================================
def extend(files: dict[str, dict]) -> None:
    """Add the data-structure fixtures.

    New keys in existing files (the existing "cases" keys are never touched):
      datastructures/linkedlist.json  "doubly", "circular"
      datastructures/queue.json       "deque"
    New files: datastructures/{hashtable,heap,binarytree,balancedtree,trie,
    graph,disjointset,rangequery,string,matrix}.json
    """
    new_keys = {
        "datastructures/linkedlist.json": {"doubly": doubly_cases(), "circular": circular_cases()},
        "datastructures/queue.json": {"deque": deque_cases()},
    }
    for path, keys in new_keys.items():
        payload = files.setdefault(path, {})
        for key, value in keys.items():
            if key in payload:
                raise SystemExit(f"reference.datastructures: {path} already has a {key!r} key")
            payload[key] = value

    CASES_SEEN.clear()
    new_files = {
        "datastructures/hashtable.json": hashtable_cases(),
        "datastructures/heap.json": heap_cases(),
        "datastructures/binarytree.json": binarytree_cases(),
        "datastructures/balancedtree.json": {"avl": avl_cases(), "redblack": redblack_cases()},
        "datastructures/trie.json": trie_cases(),
        "datastructures/graph.json": graph_cases(),
        "datastructures/disjointset.json": disjointset_cases(),
        "datastructures/rangequery.json": rangequery_cases(),
        "datastructures/string.json": string_cases(),
        "datastructures/matrix.json": matrix_cases(),
    }
    missing = ALL_BALANCE_CASES - CASES_SEEN
    if missing:
        raise SystemExit(f"reference.datastructures: balanced-tree fixtures miss {sorted(missing)}")
    for path, payload in new_files.items():
        if path in files:
            raise SystemExit(f"reference.datastructures: {path} already exists")
        files[path] = payload
