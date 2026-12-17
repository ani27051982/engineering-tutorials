# Naive string matching (Rust)

`naive_search` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `stringmatching_naive`.

```bash
cd dsa/rust
cargo run --example stringmatching_naive    # or: make run EXAMPLE=stringmatching_naive
```

## What it is

Find every position where a pattern occurs in a text by trying every alignment. It is the
baseline that KMP, Rabin-Karp and the Z-algorithm improve on, and all four share one contract:
every start index (0-based, ascending), **overlaps included**, `[]` if the pattern is longer than
the text, and an `EmptyPattern` error for an empty pattern.

## How it works

1. For each start `i` from 0 **up to and including** `n − m`:
2. compare `text[i..i+m]` with the pattern, stopping at the first mismatch;
3. if every character matched, record `i`.

## Complexity

| | |
|---|---|
| Time | O(n·m) worst case (`"aaaa…a"` searched for `"aa…ab"`); close to O(n) on typical text |
| Extra space | O(1) besides the output |

## When to use it

Short patterns and short texts, where its simplicity and cache-friendliness win (many standard
libraries use a tuned brute force for small inputs). Repeated searches in a long text, or
adversarial inputs, call for [KMP](../kmp/README.md) or [Z](../zalgorithm/README.md).

## Usage

```rust
use dsa::algorithms::stringmatching::naive::naive_search;

assert_eq!(naive_search("abracadabra", "abra")?, vec![0, 7]);
assert_eq!(naive_search("aaaa", "aa")?, vec![0, 1, 2]);
assert!(naive_search("abc", "").is_err());
```

## Common mistakes

* Loop bound `i < n − m` instead of `i <= n − m`: misses a match at the very end
  (`whole text` case).
* Underflow of `n − m` when the pattern is longer than the text (checked first here).
* Skipping past a match (`i += m`), which loses overlapping matches.

## Related lessons

[kmp](../kmp/README.md), [rabinkarp](../rabinkarp/README.md), [zalgorithm](../zalgorithm/README.md).
