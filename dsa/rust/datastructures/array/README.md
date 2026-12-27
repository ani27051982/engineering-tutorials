# Dynamic array (Rust)

`DynamicArray<T>` in [`mod.rs`](mod.rs): a growable array built by hand, the idea behind `Vec<T>`.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `array`.

```bash
cd dsa/rust
cargo run --example array    # or: make run EXAMPLE=array
```

## Concept

The array owns a fixed-size buffer of `capacity` slots and counts how many are in use (`len`).
When `push` finds the buffer full, it allocates a buffer **twice** as large and moves every
element across. Capacity starts at **4**, doubles (4 → 8 → 16 …) and never shrinks.

Doubling is the important choice: a resize that moves `n` elements happens only after about
`n/2` cheap pushes, so the cost per push averages out to O(1) ("amortised O(1)"). Growing by a
constant (say +4) would make `n` pushes cost O(n²).

`Vec` doubles too: a full `Vec` gets `max(2 × capacity, needed length)`, and its first allocation
holds 4 elements (8 for one-byte types, 1 for types over 1 KiB). The standard library documents
only that `push` is amortised O(1), not the factor. Any factor above 1 gives that, and others are in
use: Java's `ArrayList` grows by half, CPython's `list` by about an eighth. With factor f the copies
add up to at most about n · f / (f − 1): 2n for 2, 3n for 1.5, 9n for 1.125.

The buffer is a `Box<[Option<T>]>`: unused slots are `None`, so no `unsafe` is needed to leave
them uninitialised, and moving an element out is a plain `Option::take`.

## When to use it

Whenever you need an indexable sequence that grows at the end: that is most of the time, which
is why `Vec` is Rust's default collection. Avoid it when you insert or remove at the front a lot
(use a queue/deque) or need fast membership tests (use a set).

## Complexity

| Operation | Time |
|---|---|
| `push` | O(1) amortised (O(n) on the push that grows) |
| `get`, `set`, `len`, `capacity` | O(1) |
| `insert(i, x)`, `remove(i)` | O(n − i): later elements shift |
| `index_of` | O(n) |

Space: O(capacity). Once grown past 4, the capacity is below 2 × the largest length so far; it does
not come back down after `remove`.

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `push(x)` | `push(x)` | `()` |
| `get(i)` | `get(i)` | `Result<&T, DsaError>` |
| `set(i, x)` | `set(i, x)` | `Result<(), DsaError>` |
| `insert(i, x)` | `insert(i, x)`, `0 <= i <= len` | `Result<(), DsaError>` |
| `remove(i)` | `remove(i)` | `Result<T, DsaError>` (the removed value) |
| `index_of(x)` | `index_of(&x)` | `Option<usize>` (fixtures: `-1` for `None`) |
| `size()` | `len()` | `usize` |
| `capacity()` | `capacity()` | `usize` |
| `to_list()` | `to_vec()` | `Vec<T>` |

Also `new()`, `is_empty()`, `iter()` and `FromIterator` (`collect()`).

## Usage

```rust
use dsa::datastructures::array::DynamicArray;

let mut a = DynamicArray::new();
for x in 0..5 {
    a.push(x);
}
assert_eq!(a.capacity(), 8);
a.insert(0, -1)?;
assert_eq!(a.remove(5)?, 4);
assert_eq!(a.index_of(&3), Some(4));
assert!(a.get(99).is_err());
```

## Common mistakes

* **Growing before validating** the index in `insert`: a rejected call then still doubles the
  capacity (guarded by `dynamic_array_rejected_insert_does_not_grow`).
* Allowing `insert` at `len + 1`, or forgetting that `insert` at `len` is a legal append.
* Shifting in the wrong direction: `insert` must move elements from the back forwards, or it
  overwrites values before they move.
* Shrinking on `remove` (this lesson never shrinks; shrinking at ½ full can thrash).
* Negative indexes: in Rust an index is `usize`, so `get(-1)` does not even compile; the
  regression suite turns the fixtures' `-1` into an error before calling the method.
