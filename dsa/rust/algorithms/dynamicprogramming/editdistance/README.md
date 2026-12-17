# Edit distance (Rust)

`edit_distance` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `dynamicprogramming_editdistance`.

```bash
cd dsa/rust
cargo run --example dynamicprogramming_editdistance    # or: make run EXAMPLE=dynamicprogramming_editdistance
```

## What it is

The **Levenshtein distance** between two strings: the fewest single-character edits (insert,
delete, substitute, each costing 1) that turn one into the other. `kitten → sitting` takes 3
(k→s, e→i, insert g). Comparison is case-sensitive; swapping two neighbours costs 2 here
(Damerau-Levenshtein would count a transposition as 1).

## How it works

`dist[i][j]` = distance between the first `i` characters of `a` and the first `j` of `b`.

1. `dist[0][j] = j` (insert `j` characters) and `dist[i][0] = i` (delete `i`).
2. If `a[i−1] == b[j−1]`: `dist[i][j] = dist[i−1][j−1]` (the last characters match for free).
3. Otherwise `1 + min(dist[i−1][j]` (delete), `dist[i][j−1]` (insert), `dist[i−1][j−1]`
   (substitute)`)`.
4. The answer is `dist[|a|][|b|]`.

Row `i` reads only row `i − 1`, so the code keeps two rows of length `|b| + 1` and swaps them.

## Complexity

| | |
|---|---|
| Time | O(\|a\| × \|b\|) |
| Extra space | O(\|b\|) (two rows; the full table is O(\|a\| × \|b\|)) |

## When to use it

Spell checking and "did you mean", fuzzy search, DNA and protein comparison, measuring how much a
text changed. For long similar strings, banded or Myers' bit-parallel versions are faster; to
recover the edits themselves you need the full table (or Hirschberg's trick).

## Usage

```rust
use dsa::algorithms::dynamicprogramming::editdistance::edit_distance;

assert_eq!(edit_distance("kitten", "sitting"), 3);
assert_eq!(edit_distance("", "abc"), 3);
assert_eq!(edit_distance("A", "a"), 1);
```

## Common mistakes

* Forgetting to initialise row 0 and column 0 to `0..n`: wrong whenever one string is empty.
* Charging 2 for a substitution (delete + insert): that is the LCS-based "indel" distance.
* Case-insensitive comparison by accident (`"A"` vs `"a"` is 1).
* Taking the minimum of only two of the three neighbours.

## Related lessons

[longestcommonsubsequence](../longestcommonsubsequence/README.md) (same table shape),
[longestincreasingsubsequence](../longestincreasingsubsequence/README.md).
