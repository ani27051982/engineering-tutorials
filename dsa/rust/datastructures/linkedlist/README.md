# Linked lists (Rust)

Three variants, one file each:

| Variant | File | Type | In one line |
|---|---|---|---|
| Singly linked | [`mod.rs`](mod.rs) | `LinkedList<T>` | links forward, `head` and `tail` |
| Doubly linked | [`doubly.rs`](doubly.rs) | `DoublyLinkedList<T>` | links both ways, O(1) at both ends |
| Circular | [`circular.rs`](circular.rs) | `CircularLinkedList<T>` | a ring that keeps only `tail` |

The singly linked list is described first; the two variants have their own sections below.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `linkedlist`.

```bash
cd dsa/rust
cargo run --example linkedlist    # or: make run EXAMPLE=linkedlist
```

## Singly linked list

`LinkedList<T>` in [`mod.rs`](mod.rs): nodes linked forward, with `head` **and** `tail`.

### Concept

Each node stores a value and a link to the next node. `head` is the first node, `tail` the
last. The tail link makes `push_back` O(1); because links only point forward, `pop_back` must
still walk from the head to find the node before the tail.

#### Why the nodes live in a `Vec`

In Java or Python, `tail` is just a second reference to the last node. In Rust a `Box` has
exactly one owner, so a second pointer to the same node needs `Rc<RefCell<…>>` or `unsafe` raw
pointers. This lesson uses the third common Rust answer, an **arena**: nodes are stored in a
`Vec`, and a link is the node's index (`Option<usize>`). Every classic pointer manipulation
(rewiring `next` in `remove`, flipping links in `reverse`) is exactly the same; only the
"address" is an index. Freed slots go on a free list and are reused.

### When to use it

Rarely in practice: `Vec` and `VecDeque` are faster thanks to cache locality. Linked lists
shine when you already hold a position and need O(1) insert/remove there, or when you need to
splice whole lists. As a lesson they teach pointer (link) manipulation.

### Complexity

| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `peek_front`, `len` | O(1) |
| `pop_back` | O(n) |
| `find`, `remove(x)` | O(n) |
| `reverse` | O(n) time, O(1) extra space |

### API

| Fixture name | Rust | Returns |
|---|---|---|
| `push_front(x)` / `push_back(x)` | same | `()` |
| `pop_front()` / `pop_back()` | same | `Result<T, DsaError>` (`Empty`) |
| `peek_front()` | same | `Result<&T, DsaError>` |
| `find(x)` | `find(&x)` | `Option<usize>` (fixtures: `-1`) |
| `remove(x)` | `remove(&x)` | `bool`, removes the first occurrence |
| `reverse()` | same | `()`, in place by link reversal |
| `size()` / `to_list()` | `len()` / `to_vec()` | `usize` / `Vec<T>` |

Also `new()`, `is_empty()`, `iter()` and `FromIterator`.

### Usage

```rust
use dsa::datastructures::linkedlist::LinkedList;

let mut list: LinkedList<i32> = [5, 7, 5, 9].into_iter().collect();
assert!(list.remove(&5));          // first 5 only
list.reverse();
assert_eq!(list.to_vec(), vec![9, 5, 7]);
assert_eq!(list.pop_back()?, 7);
```

### Common mistakes

* Not resetting `tail` when the list becomes empty, so the next `push_back` links from a freed
  node (guarded by `linked_list_pop_back_to_empty_clears_tail`).
* Removing the last node without moving `tail` to its predecessor.
* In `reverse`, overwriting `next` before saving it (the rest of the list is lost), or forgetting
  to swap `head` and `tail` afterwards.
* Calling `pop_back` O(1): only a doubly linked list can do that.

## Doubly linked list

`DoublyLinkedList<T>` in [`doubly.rs`](doubly.rs). Every node has `prev` and `next`; the list keeps
`head`, `tail` and `len`.

### How it works

1. `push_front(x)`: the new node's `next` is the old head; the old head's `prev` becomes the new
   node (or, in an empty list, `tail` does). `push_back` is the mirror image.
2. `pop_back()`: the tail's `prev` is the new tail, so no walk is needed: O(1), unlike the singly
   list. Unlinking any node rewires `prev.next` and `next.prev` (or `head` / `tail` at the ends).
3. `get(i)` / `insert(i, x)` / `remove_at(i)` walk from whichever end is nearer:
   O(min(i, n − i)).
4. `insert(i, x)` in the middle changes four links: `node.prev`, `node.next`, `before.next` and
   `after.prev`.
5. `reverse()` swaps `prev` and `next` in every node, then swaps `head` and `tail`.

Invariants: `head.prev` and `tail.next` are `None`; `n.next.prev == n` for every node; both ends
are `None` exactly when the list is empty. `to_vec_reverse()` walks the `prev` links, so a broken
back link shows up even when `to_vec()` looks right.

| Operation | Time |
|---|---|
| `push_*`, `pop_*`, `peek_*`, `len` | O(1) |
| `get`, `insert`, `remove_at` | O(min(i, n − i)) |
| `find`, `remove(x)`, `reverse`, `to_vec`, `to_vec_reverse` | O(n) |

| Fixture name | Rust | Returns |
|---|---|---|
| `push_front(x)` / `push_back(x)` | same | `()` |
| `pop_front()` / `pop_back()` / `peek_front()` / `peek_back()` | same | `Result<T or &T, DsaError>` (`Empty`) |
| `get(i)` / `insert(i, x)` / `remove_at(i)` | same, `i: usize` | `Result<_, DsaError>` (`IndexOutOfBounds`) |
| `find(x)` / `remove(x)` | `find(&x)` / `remove(&x)` | `Option<usize>` / `bool` |
| `reverse()` | same | `()` |
| `size()` / `to_list()` / `to_list_reverse()` | `len()` / `to_vec()` / `to_vec_reverse()` | |

```rust
use dsa::datastructures::linkedlist::doubly::DoublyLinkedList;

let mut list: DoublyLinkedList<i32> = [1, 2, 4].into_iter().collect();
list.insert(2, 3)?;
assert_eq!(list.to_vec_reverse(), vec![4, 3, 2, 1]);
assert_eq!(list.pop_back()?, 4); // O(1)
```

**Use it** when you hold positions and remove or insert there often (an LRU cache pairs a hash map
with a doubly linked list), or need both ends. **Avoid it** when you mostly index or scan: two links
per element and poor cache locality make `Vec`/`VecDeque` faster.

**Common mistakes**: popping the only node but clearing just one end
(`doubly_pop_last_node_clears_both_head_and_tail`); forgetting `after.prev = node` in a middle
insert (`doubly_insert_middle_fixes_both_back_links`); swapping the links in `reverse` but not
`head`/`tail` (`doubly_reverse_swaps_head_and_tail`).

## Circular linked list

`CircularLinkedList<T>` in [`circular.rs`](circular.rs). A singly linked **ring**: the last node
links back to the first. It keeps **only** `tail`; `tail.next` is the head.

### How it works

1. `push_front(x)`: link the new node between `tail` and the old head. A single node links to itself.
2. `push_back(x)`: `push_front(x)`, then `tail = tail.next` (the new node becomes the tail).
3. `pop_front()`: unlink `tail.next`; popping the last node sets `tail` to `None`.
4. `rotate(k)`: advance `tail` `k mod len` steps, so the head moves forward `k` places with no
   relinking: `[1,2,3,4,5]` rotated by 2 is `[3,4,5,1,2]`.
5. `cycle(n)`: the first `n` values met walking from the head, wrapping round.
6. `josephus(k)`: starting with the head as 1, remove every `k`-th node until the ring is empty;
   values 1..=7 with k = 3 come out `[3, 6, 2, 7, 5, 1, 4]`. Removing a node needs its predecessor,
   so the walk always keeps the node *before* the one being counted.

| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `peek_front`, `peek_back`, `len` | O(1) |
| `rotate(k)` | O(k mod n) |
| `cycle(n)` | O(n) |
| `find`, `remove(x)`, `to_vec` | O(n) |
| `josephus(k)` | O(n·k) |

| Fixture name | Rust | Notes |
|---|---|---|
| `rotate(k)` | `rotate(k: usize)` | a negative `k` cannot be written |
| `cycle(n)` | `cycle(n: usize) -> Vec<T>` | |
| `josephus(k)` | `josephus(k: NonZeroUsize) -> Vec<T>` | `k = 0` is rejected by the type |
| `find(x)` / `remove(x)` | `find(&x)` / `remove(&x)` | `Option<usize>` / `bool` |
| `size()` / `to_list()` | `len()` / `to_vec()` | |

```rust
use dsa::datastructures::linkedlist::circular::CircularLinkedList;
use std::num::NonZeroUsize;

let mut ring: CircularLinkedList<i32> = (1..=7).collect();
ring.rotate(2);
assert_eq!(ring.cycle(9), vec![3, 4, 5, 6, 7, 1, 2, 3, 4]);
let mut people: CircularLinkedList<i32> = (1..=7).collect();
assert_eq!(people.josephus(NonZeroUsize::new(3).unwrap()), vec![3, 6, 2, 7, 5, 1, 4]);
```

**Use it** for round-robin scheduling, turn-taking, and any "walk forever and wrap" problem.
**Avoid it** when you need `pop_back` (O(n) here) or random access.

**Common mistakes**: removing the tail without moving `tail` back to its predecessor
(`circular_remove_tail_moves_tail_back`); a lone node that does not point to itself, or a stale
`tail` after popping it (`circular_single_node_points_to_itself`); rotating `k` steps instead of
`k mod n` (`circular_rotate_uses_k_mod_size`); walking with `while node != null`, which never ends
in a ring (count the steps instead).

## Related lessons

[Dynamic array](../array/README.md) (the contiguous alternative), [stack](../stack/README.md) and
[queue / deque](../queue/README.md) (what lists are often used to build),
[hash table](../hashtable/README.md) (chaining keeps a small list per bucket).

