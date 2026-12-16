# Singly linked list (Rust)

`LinkedList<T>` in [`mod.rs`](mod.rs): nodes linked forward, with `head` **and** `tail`.

## Concept

Each node stores a value and a link to the next node. `head` is the first node, `tail` the
last. The tail link makes `push_back` O(1); because links only point forward, `pop_back` must
still walk from the head to find the node before the tail.

### Why the nodes live in a `Vec`

In Java or Python, `tail` is just a second reference to the last node. In Rust a `Box` has
exactly one owner, so a second pointer to the same node needs `Rc<RefCell<…>>` or `unsafe` raw
pointers. This lesson uses the third common Rust answer, an **arena**: nodes are stored in a
`Vec`, and a link is the node's index (`Option<usize>`). Every classic pointer manipulation
(rewiring `next` in `remove`, flipping links in `reverse`) is exactly the same; only the
"address" is an index. Freed slots go on a free list and are reused.

## When to use it

Rarely in practice: `Vec` and `VecDeque` are faster thanks to cache locality. Linked lists
shine when you already hold a position and need O(1) insert/remove there, or when you need to
splice whole lists. As a lesson they teach pointer (link) manipulation.

## Complexity

| Operation | Time |
|---|---|
| `push_front`, `push_back`, `pop_front`, `peek_front`, `len` | O(1) |
| `pop_back` | O(n) |
| `find`, `remove(x)` | O(n) |
| `reverse` | O(n) time, O(1) extra space |

## API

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

## Usage

```rust
use dsa::datastructures::linkedlist::LinkedList;

let mut list: LinkedList<i32> = [5, 7, 5, 9].into_iter().collect();
assert!(list.remove(&5));          // first 5 only
list.reverse();
assert_eq!(list.to_vec(), vec![9, 5, 7]);
assert_eq!(list.pop_back()?, 7);
```

## Common mistakes

* Not resetting `tail` when the list becomes empty, so the next `push_back` links from a freed
  node (guarded by `linked_list_pop_back_to_empty_clears_tail`).
* Removing the last node without moving `tail` to its predecessor.
* In `reverse`, overwriting `next` before saving it (the rest of the list is lost), or forgetting
  to swap `head` and `tail` afterwards.
* Calling `pop_back` O(1): only a doubly linked list can do that.
