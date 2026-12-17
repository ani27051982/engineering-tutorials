# Knuth-Morris-Pratt (Rust)

`prefix_function` and `kmp_search` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `stringmatching_kmp`.

```bash
cd dsa/rust
cargo run --example stringmatching_kmp    # or: make run EXAMPLE=stringmatching_kmp
```

## What it is

Pattern search that never re-reads the text. When a partial match fails, the naive search slides
the pattern by one and starts over; KMP knows from the pattern alone how much of the partial match
is still useful. That knowledge is the **prefix function**: `pi[i]` = length of the longest
*proper* prefix of `pattern[0..=i]` that is also its suffix (`"ababaca"` → `[0,0,1,2,3,0,1]`).

## How it works

**Prefix function.** `k` = current border length. For each `i >= 1`: while `k > 0` and
`p[i] != p[k]`, fall back to the next shorter border `k = pi[k − 1]`; if `p[i] == p[k]`, `k += 1`;
store `pi[i] = k`.

**Search.** `k` = how many pattern characters match so far. For each text character: fall back
with `k = pi[k − 1]` while it mismatches; extend on a match; when `k == m`, report `i + 1 − m` and
set `k = pi[m − 1]` so the next match may overlap this one.

`k` rises by at most one per step and every fall-back lowers it, so both loops are linear
(amortised).

## Complexity

| | |
|---|---|
| Time | O(n + m) |
| Extra space | O(m) for the prefix function |

## When to use it

Guaranteed linear-time search (no bad cases), streaming text (it only moves forward), and the
prefix function on its own: periods of a string, counting prefix occurrences, building string
automata. For a single short search, naive or the standard library is usually just as fast.

## Usage

```rust
use dsa::algorithms::stringmatching::kmp::{kmp_search, prefix_function};

assert_eq!(prefix_function("abab"), vec![0, 0, 1, 2]);
assert_eq!(kmp_search("abababa", "aba")?, vec![0, 2, 4]);
```

## Common mistakes

* Resetting `k` to 0 after a match: misses overlapping matches (`overlapping`, `self-overlapping`).
* Mixing in the `pi[0] = −1` convention from some textbooks.
* Using `if` instead of `while` for the fall-back.
* Counting the whole string as its own border (the prefix must be *proper*).

## Related lessons

[naive](../naive/README.md), [zalgorithm](../zalgorithm/README.md) (another linear method),
[rabinkarp](../rabinkarp/README.md).
