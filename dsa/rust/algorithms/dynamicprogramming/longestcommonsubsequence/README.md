# Longest common subsequence (Rust)

`lcs` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `dynamicprogramming_longestcommonsubsequence`.

```bash
cd dsa/rust
cargo run --example dynamicprogramming_longestcommonsubsequence    # or: make run EXAMPLE=dynamicprogramming_longestcommonsubsequence
```

## What it is

A subsequence keeps characters in order but may skip some ("ace" is a subsequence of "abcde").
The longest common subsequence (LCS) of two strings is the longest string that is a subsequence of
both; `lcs` returns its length. It is the core of `diff`, and of DNA sequence comparison.

## How it works

1. `table[i][j]` = LCS length of the first `i` characters of `a` and the first `j` of `b`.
   Row 0 and column 0 are 0 (an empty prefix has nothing in common).
2. For each `i`, `j`:
   * if `a[i − 1] == b[j − 1]`, that character extends the best of the shorter prefixes:
     `table[i − 1][j − 1] + 1`;
   * otherwise drop the last character of one string: `max(table[i − 1][j], table[i][j − 1])`.
3. The answer is `table[len a][len b]`.

Strings are compared as Unicode `char`s, not bytes, so "é" counts once.

## Complexity

| | |
|---|---|
| Time | O(len a × len b) |
| Extra space | O(len a × len b); two rows suffice if only the length is needed |

## When to use it

File and text diffs, version control merges, spell-check suggestions, bioinformatics alignment,
and as the base of edit distance.

## Usage

```rust
use dsa::algorithms::dynamicprogramming::longestcommonsubsequence::lcs;

assert_eq!(lcs("AGGTAB", "GXTXAYB"), 4); // "GTAB"
assert_eq!(lcs("abc", "def"), 0);
```

## Common mistakes

* Confusing subsequence (gaps allowed) with substring (contiguous): different recurrences.
* Off-by-one between table indexes (prefix lengths) and string indexes (`i − 1`).
* Indexing a `&str` by bytes, which panics or miscounts on non-ASCII text.
