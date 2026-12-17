# Rabin-Karp (Rust)

`rabin_karp_hash` and `rabin_karp_search` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `stringmatching_rabinkarp`.

```bash
cd dsa/rust
cargo run --example stringmatching_rabinkarp    # or: make run EXAMPLE=stringmatching_rabinkarp
```

## What it is

Pattern search by **hashing**: compare a number per window instead of a whole string, and compare
characters only when the numbers agree. A *rolling* hash updates the window's number in O(1) as the
window slides one character.

## How it works

The hash, fixed so all six languages agree: `h = 0`, then for every byte
`h = (h · 256 + byte) mod 1_000_000_007` (`"" → 0`). Every intermediate value stays below 2⁵³.

1. Hash the pattern and the first window `text[0..m]`; `high = 256^(m−1) mod p` is the weight of
   a window's first byte.
2. For each window start `i`: if the hashes are equal the window is only a **candidate**: compare
   it byte by byte before reporting it. (`"cavsow"` and `"wxuuev"` share a hash.)
3. Roll: `h = (((h − out · high) mod p) · 256 + in) mod p`. In Rust the subtraction is written
   `(h + p − (out · high mod p)) mod p` so unsigned arithmetic never goes negative; languages with a signed `%`
   must normalise a negative remainder instead.

## Complexity

| | |
|---|---|
| Time | O(n + m) expected; O(n·m) worst case if many windows collide |
| Extra space | O(1) besides the output |

## When to use it

Searching for **many patterns of the same length** at once (put their hashes in a set), plagiarism
and duplicate detection, the rolling hash in rsync and content-defined chunking, and 2-D pattern
search. For one pattern with a guarantee, prefer KMP or Z.

## Usage

```rust
use dsa::algorithms::stringmatching::rabinkarp::{rabin_karp_hash, rabin_karp_search};

assert_eq!(rabin_karp_hash("ab"), 97 * 256 + 98);
assert_eq!(rabin_karp_search("cavsowwxuuevcavsow", "wxuuev")?, vec![6]);
```

## Common mistakes

* Reporting hash hits without verifying them (would return `[0, 6, 12]` above).
* A negative remainder after the subtraction (Java, Go, JS and C `%` can return negatives).
* Overflow in `h · 256 + byte` with a too-large modulus or 32-bit integers.
* Recomputing each window's hash from scratch (O(n·m) always).

## Related lessons

[naive](../naive/README.md), [kmp](../kmp/README.md), [fastpower](../../math/fastpower/README.md)
(`256^(m−1) mod p`), [hashtable](../../../datastructures/hashtable/README.md).
