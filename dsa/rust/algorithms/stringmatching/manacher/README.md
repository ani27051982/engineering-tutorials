# Manacher's algorithm (Rust)

`manacher` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `stringmatching_manacher`.

```bash
cd dsa/rust
cargo run --example stringmatching_manacher    # or: make run EXAMPLE=stringmatching_manacher
```

## What it is

The longest palindromic substring in O(n), the **leftmost** one on ties: `"babad"` → `"bab"`,
`"cbbd"` → `"bb"`, `""` → `""`. Expanding around each of the 2n − 1 centres is O(n²); Manacher
reuses the mirror image of positions inside the rightmost palindrome found so far.

## How it works

1. Interleave a separator: `t = #a#b#…#` (here `None` between the bytes, so a real `#` in the text
   cannot be confused with it). Now every palindrome, even or odd, has a centre in `t`.
2. `p[i]` = radius of the longest palindrome of `t` centred at `i`. It equals the length of the
   corresponding palindrome in `s`, which starts at `(i − p[i]) / 2`.
3. Keep `center` and `right` of the palindrome reaching furthest right. For `i < right`, the
   mirror `2·center − i` already knows a lower bound: `p[i] = min(right − i, p[mirror])`. Then
   expand directly, and move the box if `i + p[i] > right`.
4. Pick the largest radius, on equal length the smallest start.

## Complexity

| | |
|---|---|
| Time | O(n) (`right` only moves forward) |
| Extra space | O(n) for `t` and `p` |

## When to use it

Longest palindrome, counting all palindromic substrings (Σ ⌈p[i]/2⌉), palindromic
factorisation, and DNA analysis (reverse-complement palindromes). For a one-off check of short
strings, expand-around-centre is simpler.

## Usage

```rust
use dsa::algorithms::stringmatching::manacher::manacher;

assert_eq!(manacher("babad"), "bab");
assert_eq!(manacher("forgeeksskeegfor"), "geeksskeeg");
```

## Common mistakes

* Only odd-length centres (`"cbbd"` would give `"c"`).
* Rightmost instead of leftmost on ties (`"babad"` → `"aba"`).
* Off-by-one converting a centre in `t` back to a start in `s`.
* Using a separator character that can occur in the text.

## Related lessons

[zalgorithm](../zalgorithm/README.md), [validpalindrome](../../twopointers/validpalindrome/README.md).
