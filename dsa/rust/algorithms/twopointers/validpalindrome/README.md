# Valid palindrome (Rust)

`is_palindrome` in [`mod.rs`](mod.rs).

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `twopointers_validpalindrome`.

```bash
cd dsa/rust
cargo run --example twopointers_validpalindrome    # or: make run EXAMPLE=twopointers_validpalindrome
```

## What it is

A text is a palindrome here if it reads the same forwards and backwards after keeping only ASCII
letters and digits and ignoring case: "A man, a plan, a canal: Panama" is one. The empty string
(or one with no letters or digits) counts as a palindrome.

## How it works

1. Keep only ASCII alphanumeric bytes, lower-cased.
2. `left = 0`, `right = len − 1`; while `left < right`, the bytes must match; move both inward.
3. Any mismatch returns `false`; meeting in the middle returns `true`.

Filtering to ASCII first makes byte indexing safe: every kept character is exactly one byte.

## Complexity

| | |
|---|---|
| Time | O(n) |
| Extra space | O(n) for the filtered bytes (O(1) if the pointers skip characters in place) |

## When to use it

Input validation puzzles, as the base of "valid palindrome after removing one character", and as
the simplest example of pointers moving toward each other.

## Usage

```rust
use dsa::algorithms::twopointers::validpalindrome::is_palindrome;

assert!(is_palindrome("A man, a plan, a canal: Panama"));
assert!(!is_palindrome("race a car"));
assert!(is_palindrome(""));
```

## Common mistakes

* Forgetting to lower-case, or treating digits as punctuation (`"0P"` is not a palindrome).
* Slicing a `&str` by byte index next to non-ASCII characters (panics in Rust).
* Comparing `text == reversed(text)` without filtering first.
