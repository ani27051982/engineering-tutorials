# Strings: string builder and classic string functions (Rust)

| Part | File | Items |
|---|---|---|
| String builder | [`builder.rs`](builder.rs) | `StringBuilder` |
| Classic functions | [`mod.rs`](mod.rs) | `reverse_words`, `is_anagram`, `rle_encode`, `rle_decode`, `longest_common_prefix` |

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `string`.

```bash
cd dsa/rust
cargo run --example string    # or: make run EXAMPLE=string
```

## What it is

A string is an array of characters, so the array lessons apply. Appending one character at a time
to an immutable string copies the whole string every time (O(n²) for n appends), which is why every
language has a growable buffer: Java and C# `StringBuilder`, Python's `"".join`, Rust's own
`String`. The builder here makes that buffer visible with an explicit, doubling capacity.

The functions are the interview classics, each one pass with the right helper structure.

**Characters in Rust.** A `String` is UTF-8 bytes; one `char` takes 1 to 4 bytes, so `s[i]` does not
exist (it could split a character). Everything here works on `char`s, so it is correct for any
Unicode text, not only ASCII.

## How it works

**StringBuilder** (`Vec<char>` plus an explicit capacity):

1. Capacity starts at 16. Before adding k characters, if `len + k > capacity`, double the capacity
   (as often as needed) and only then copy. Doubling makes appends O(1) amortised per character.
2. `insert(i, s)` checks capacity exactly like `append`, then shifts the tail right.
3. `delete(start, end)` removes the half-open range `start..end` and shifts the tail left.
4. Capacity never shrinks; `clear` keeps it. `to_string()` (via `Display`) builds the `String`.

**Functions**:

| Function | Step by step | Time |
|---|---|---|
| `reverse_words(s)` | split on `' '`, drop the empty pieces (this collapses repeated spaces), reverse, join with one space | O(n) |
| `is_anagram(a, b)` | count each character of `a` up and of `b` down in a `HashMap`; all counts 0 means anagram | O(n) |
| `rle_encode(s)` | walk runs of equal characters, write decimal count then character, counts of 1 included: `"aaabcc"` → `"3a1b2c"` | O(n) |
| `rle_decode(s)` | parse a count (no 0, no leading zero), then one character, repeat it, continue | O(output) |
| `longest_common_prefix(list)` | start with the first string, shrink it against each other string | O(total length) |

`rle_encode` rejects input containing digits (`RleError::DigitInInput`), because `"1"` would encode
as `"11"` and could not be decoded. `rle_decode` reports `MissingCount`, `BadCount` (0, leading
zero, overflow) or `CountWithoutCharacter` with the position.

## Complexity

| Operation | Time |
|---|---|
| `append(s)` | O(k) amortised, k = characters added |
| `insert`, `delete` | O(n), shifts the tail |
| `char_at`, `len`, `capacity` | O(1) |
| `reverse`, `to_string` | O(n) |
| the functions | see the table above |

## When to use it

Use a builder (in Rust: `String::with_capacity` and `push_str`, or `format!`/`write!`) whenever you
build text in a loop. The functions are building blocks: word reversal for tokenising, anagram
counting for grouping and sliding-window problems, RLE for simple compression of data with long runs
(bitmaps, fax images) — it makes text **without** runs twice as long.

## API

| Fixture name | Rust | Returns |
|---|---|---|
| builder `append(s)` | same | `()` |
| builder `insert(i, s)` / `delete(start, end)` | same | `Result<(), DsaError>` |
| builder `char_at(i)` | same | `Result<char, DsaError>` |
| builder `reverse()`, `clear()` | same | `()` |
| builder `to_string()`, `size()`, `capacity()` | `to_string()`, `len()`, `capacity()` | |
| `reverse_words(s)`, `is_anagram(a, b)` | same | `String` / `bool` |
| `rle_encode(s)` / `rle_decode(s)` | same | `Result<String, RleError>` |
| `longest_common_prefix(list)` | same, any `&[S: AsRef<str>]` | `String` |

## Usage

```rust
use dsa::datastructures::string::builder::StringBuilder;
use dsa::datastructures::string::{longest_common_prefix, reverse_words, rle_decode, rle_encode};

let mut sb = StringBuilder::new();
sb.append("world");
sb.insert(0, "hello ")?;
assert_eq!(sb.to_string(), "hello world");

assert_eq!(reverse_words("  the sky   is blue "), "blue is sky the");
assert_eq!(rle_encode("aaabcc")?, "3a1b2c");
assert_eq!(rle_decode("12a")?, "aaaaaaaaaaaa");
assert_eq!(longest_common_prefix(&["flower", "flow", "flight"]), "fl");
```

## Common mistakes

* Checking capacity in `append` but not in `insert` (`string_builder_insert_triggers_growth`).
* Writing `"a"` instead of `"1a"` for a run of one, which makes decoding ambiguous
  (`rle_encode_writes_count_one`).
* Reading one digit as the whole count, so `"12a"` decodes as one `1` and two `a`s
  (`rle_decode_multi_digit_counts`).
* `split(' ')` without dropping the empty pieces, leaving double spaces (`reverse_words_collapses_multiple_spaces`).
* Indexing a Rust string by byte and splitting a multi-byte character.

## Related lessons

[Dynamic array](../array/README.md) (the same doubling), [trie](../trie/README.md),
[hash table](../hashtable/README.md) (character counts),
[KMP](../../algorithms/stringmatching/kmp/README.md) and the other string-matching lessons,
[sliding window](../../algorithms/slidingwindow/README.md).
