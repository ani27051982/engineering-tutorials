# Z-algorithm (Rust)

`z_array` and `z_search` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `stringmatching_zalgorithm`.

```bash
cd dsa/rust
cargo run --example stringmatching_zalgorithm    # or: make run EXAMPLE=stringmatching_zalgorithm
```

## What it is

The **Z-array** of a string: `z[i]` = length of the longest common prefix of `s` and `s[i..]`. By
this definition `z[0] = len(s)` (some texts write 0 there; this course does not):
`"aabxaab"` → `[7, 1, 0, 0, 3, 1, 0]`. Searching a pattern is then one Z-array of `pattern + text`.

## How it works

**Z-array in O(n).** Keep the *Z-box* `[left, right)`: the match with the prefix that reaches
furthest right. For each `i >= 1`:

1. If `i < right`, position `i` mirrors position `i − left` of the prefix, so start from
   `z[i] = min(right − i, z[i − left])` instead of 0.
2. Extend `z[i]` by direct comparison while characters match.
3. If `i + z[i] > right`, the box becomes `[i, i + z[i])`.

`right` only moves forward and every successful comparison moves it, so the total is linear.

**Search.** Compute `z` of `pattern + text` with **no separator** (a `$` could occur in the text).
Every `i` in `m..=n` with `z[i] >= m` starts a match at `i − m`; `>=` because without a separator
a match may run on past the pattern's length.

## Complexity

| | |
|---|---|
| Time | O(n + m) |
| Extra space | O(n + m) for the concatenation and its Z-array |

## When to use it

Linear-time search that is simpler to get right than KMP, string periodicity, counting distinct
substrings, and problems that need "how far does each suffix agree with the prefix".

## Usage

```rust
use dsa::algorithms::stringmatching::zalgorithm::{z_array, z_search};

assert_eq!(z_array("aaaaa"), vec![5, 4, 3, 2, 1]);
assert_eq!(z_search("banana", "ana")?, vec![1, 3]);
```

## Common mistakes

* The `z[0] = 0` convention.
* A separator character that can also appear in the text, creating fake matches.
* Testing `z[i] == m` instead of `>= m` when there is no separator.
* Forgetting the `min(right − i, …)` cap, which reads beyond what is known to match.

## Related lessons

[kmp](../kmp/README.md), [manacher](../manacher/README.md) (same "reuse the rightmost box" idea),
[naive](../naive/README.md).
