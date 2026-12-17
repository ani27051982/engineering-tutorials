# Stack (Rust)

`Stack<T>` in [`mod.rs`](mod.rs): last in, first out (LIFO).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `stack`.

```bash
cd dsa/rust
cargo run --example stack    # or: make run EXAMPLE=stack
```

## Concept

Only the most recently pushed element is reachable. The stack wraps a `Vec<T>` whose **end** is
the top, so `push` and `pop` never move other elements.

## When to use it

Undo history, matching brackets, evaluating expressions, backtracking, iterative depth-first
search, and anything that "returns to the most recent unfinished thing" (that is what the call
stack does). The integration suite uses it to reverse a queue.

## Complexity

| Operation | Time |
|---|---|
| `push` | O(1) amortised |
| `pop`, `peek`, `len`, `is_empty` | O(1) |

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `push(x)` | `push(x)` | `()` |
| `pop()` | `pop()` | `Result<T, DsaError>` (`Empty` when empty) |
| `peek()` | `peek()` | `Result<&T, DsaError>` |
| `size()` | `len()` | `usize` |
| `is_empty()` | `is_empty()` | `bool` |

## Usage

```rust
use dsa::datastructures::stack::Stack;

let mut s = Stack::new();
s.push(1);
s.push(2);
assert_eq!(s.peek()?, &2);
assert_eq!(s.pop()?, 2);
assert_eq!(s.pop()?, 1);
assert!(s.pop().is_err());
```

## Common mistakes

* Using the **front** of a `Vec` as the top (`insert(0, x)` / `remove(0)`), which makes every
  operation O(n).
* Panicking (`unwrap`) on an empty stack instead of returning an error the caller can handle.
* Confusing `peek` (look) with `pop` (look and remove).
