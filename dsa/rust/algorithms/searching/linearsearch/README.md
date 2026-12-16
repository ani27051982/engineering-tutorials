# Linear search (Rust)

`linear_search` in [`mod.rs`](mod.rs).

## What it is

The simplest search: look at each element in turn until one equals the target. It needs no order
and no preprocessing, so it works on any slice.

## How it works

1. Start at index 0.
2. If `items[i] == target`, return `Some(i)`: the **first** match.
3. Otherwise move to `i + 1`; after the last element return `None`.

The Rust version is one line: `items.iter().position(|item| item == target)`.

## Complexity

| | |
|---|---|
| Time | O(1) best (first element), O(n) average and worst |
| Extra space | O(1) |

## When to use it

Unsorted data, small slices (a few dozen elements, where it beats binary search in practice), a
single lookup that does not justify sorting first, or a predicate that is not an order
(`position(|x| x.is_negative())`).

## Usage

```rust
use dsa::algorithms::searching::linearsearch::linear_search;

assert_eq!(linear_search(&[7, 3, 9, 3], &3), Some(1)); // first match
assert_eq!(linear_search(&["a", "b"], &"z"), None);
```

## Common mistakes

* Searching the same large collection over and over: sort once and binary search, or use a hash
  set.
* Returning the last match instead of the first by not stopping early.
* Returning `-1` (or `usize::MAX`) as a magic value; `Option` makes "not found" explicit.
