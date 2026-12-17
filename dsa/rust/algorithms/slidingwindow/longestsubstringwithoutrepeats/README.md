# Longest substring without repeating characters (Rust)

`longest_substring_without_repeats` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `slidingwindow_longestsubstringwithoutrepeats`.

```bash
cd dsa/rust
cargo run --example slidingwindow_longestsubstringwithoutrepeats    # or: make run EXAMPLE=slidingwindow_longestsubstringwithoutrepeats
```

## What it is

The longest substring (contiguous) whose characters are all different, the **leftmost** one on
ties: `"abcabcbb"` gives `"abc"`, `"pwwkew"` gives `"wke"`. The length is `result.len()`.

## How it works

A **variable-size window** `[start, i]` that always holds distinct characters, plus `last[ch]`, the
index where each character was last seen (a 256-entry array, one per byte value):

1. For each index `i`, if `s[i]` was last seen at `j >= start`, it is inside the window: move
   `start` to `j + 1`. If `j < start` it is already outside; leave `start` alone.
2. Record `last[s[i]] = i`.
3. If the window is **strictly** longer than the best, remember it.

`start` never moves backwards and `i` only moves forward, so each index is handled once.

## Complexity

| | |
|---|---|
| Time | O(n) |
| Extra space | O(1) (a 256-entry table; a hash map for general alphabets) |

## When to use it

Longest run of unique items (tokens, user actions, network packets), and as the template for
"longest window satisfying a condition that breaks by adding an element".

## Usage

```rust
use dsa::algorithms::slidingwindow::longestsubstringwithoutrepeats::longest_substring_without_repeats;

assert_eq!(longest_substring_without_repeats("abcabcbb"), "abc");
assert_eq!(longest_substring_without_repeats("abba"), "ab");
assert_eq!(longest_substring_without_repeats(""), "");
```

## Common mistakes

* Moving `start` backwards to an old occurrence (`"abba"` must give `"ab"`, not `"ba"` or longer).
* Updating the best on `>=`, which returns a later window on ties (`"pwwkew"` → `"kew"`).
* Shrinking the window one step at a time with a set: correct but more work than the jump.

## Related lessons

[maxsumsubarray](../maxsumsubarray/README.md), [minimumwindowsubstring](../minimumwindowsubstring/README.md),
[hashtable](../../../datastructures/hashtable/README.md).
