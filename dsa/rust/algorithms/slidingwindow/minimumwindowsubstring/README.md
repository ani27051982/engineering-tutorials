# Minimum window substring (Rust)

`minimum_window_substring` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `slidingwindow_minimumwindowsubstring`.

```bash
cd dsa/rust
cargo run --example slidingwindow_minimumwindowsubstring    # or: make run EXAMPLE=slidingwindow_minimumwindowsubstring
```

## What it is

The shortest substring of `s` that contains every character of `t`, **counting repeats** (`t =
"aa"` needs two `a`s); the leftmost among the shortest; `""` if there is none or `t` is empty.
Case-sensitive: `("aAbB", "ab")` gives `"aAb"`.

## How it works

`need[ch]` = how many more copies of `ch` the window needs (negative means a surplus) and `missing`
= the total still needed, initially `|t|`.

1. **Expand**: move `right` over `s`. If `need[s[right]] > 0` the character fills a gap, so
   `missing −= 1`; then `need[s[right]] −= 1`.
2. **Shrink** while `missing == 0` (the window is valid): record it if it is strictly shorter than
   the best, then remove `s[left]`: `need[s[left]] += 1`, and if that becomes positive a required
   copy just left, so `missing += 1`. Advance `left`.

Both ends only move forward: every index enters and leaves the window once.

## Complexity

| | |
|---|---|
| Time | O(\|s\| + \|t\|) |
| Extra space | O(1) (256-entry table; a hash map for general alphabets) |

## When to use it

Shortest snippet containing all search terms, smallest time span covering all required events, and
as the template for "shortest window satisfying a condition that keeps holding as the window grows".

## Usage

```rust
use dsa::algorithms::slidingwindow::minimumwindowsubstring::minimum_window_substring;

assert_eq!(minimum_window_substring("ADOBECODEBANC", "ABC"), "BANC");
assert_eq!(minimum_window_substring("a", "aa"), "");
assert_eq!(minimum_window_substring("aAbB", "ab"), "aAb");
```

## Common mistakes

* Ignoring multiplicity (a set of needed characters): `("a", "aa")` would give `"a"`.
* Case folding.
* Recording a window on `<=`, which returns a later one on ties.
* Decrementing `missing` for surplus copies (only when `need[ch] > 0` before the decrement).

## Related lessons

[longestsubstringwithoutrepeats](../longestsubstringwithoutrepeats/README.md),
[maxsumsubarray](../maxsumsubarray/README.md).
