# Strings: string builder and classic string exercises (R)

| Item | File | Name |
|---|---|---|
| Mutable string buffer | [`string_builder.R`](string_builder.R) | class `StringBuilder` (R6) |
| Reverse the words | [`reverse_words.R`](reverse_words.R) | `reverse_words(s)` |
| Anagram check | [`is_anagram.R`](is_anagram.R) | `is_anagram(a, b)` |
| Run-length encoding | [`run_length_encoding.R`](run_length_encoding.R) | `rle_encode(s)`, `rle_decode(s)` |
| Longest common prefix | [`longest_common_prefix.R`](longest_common_prefix.R) | `longest_common_prefix(strings)` |
| Shared input checks | [`string_checks.R`](string_checks.R) | `ds_check_string()`, `ds_string_chars()` |

## Concept
In R, as in Java, Python and JavaScript, strings are **immutable values**:
`paste0(s, "x")` builds a new string and copies the old one. Building a
string piece by piece in a loop therefore costs O(n²). A **string builder**
keeps the characters in a buffer with spare room, like a
[dynamic array](../array/README.md), so appends are amortised O(k).

The exercises practise the basic string techniques: splitting and joining
(reverse words), counting tables (anagrams), runs (run-length encoding) and
column-wise scanning (longest common prefix).

## How it works
**StringBuilder.** A character vector `buf` with one character per slot and
a length `len`; the text is `buf[1..len]`. Capacity starts at **16**; when
`len + k` would exceed it, the capacity **doubles repeatedly** until the text
fits. That check runs for `insert` as well as `append`. `insert(i, s)`
shifts the tail right by `k`; `delete(start, end)` removes the half-open
range `[start, end)` by shifting the tail left; `clear()` keeps the capacity.

**reverse_words(s).** A word is a maximal run of characters other than the
space `" "`. Split on single spaces, drop the empty pieces that repeated,
leading and trailing spaces leave, reverse, join with single spaces.

**is_anagram(a, b).** Same multiset of characters, case-sensitive, spaces and
punctuation included. Count every character code of both strings
(`tabulate()` is the counting loop) and compare the tables: O(n).

**rle_encode / rle_decode.** Every run becomes its length in decimal followed
by the character, counts of 1 included: `"aaabcc"` ↔ `"3a1b2c"`, twelve a's ↔
`"12a"`. Decoding reads the grammar `([1-9][0-9]* non-digit)*`, so a missing
count, a count of 0 or with a leading zero, and digits at the end are errors.
Encoding a string that contains a digit is an error: the result could not be
decoded unambiguously. Base R's `rle()` finds the runs.

**longest_common_prefix(strings).** Compare the strings column by column (all
first characters, then all second characters, ...) and stop at the first
column where a string ends or two characters differ. `""` for an empty list.

## Complexity
| Operation | Time |
|---|---|
| `append(s)` | amortised O(k), k = `nchar(s)` |
| `insert(i, s)`, `delete(start, end)` | O(n + k) |
| `char_at`, `length`, `capacity`, `clear` | O(1) |
| `reverse`, `to_string` | O(n) |
| `reverse_words`, `is_anagram`, `rle_encode` | O(n) |
| `rle_decode` | O(n + output length) |
| `longest_common_prefix` | O(total characters) worst case |

## When to use / when not
* A builder pays off when a string is assembled from many pieces in a loop.
  In idiomatic R the same effect comes from collecting pieces in a vector and
  calling `paste0(pieces, collapse = "")` once.
* Run-length encoding compresses data with long runs (simple images, fax,
  genome runs); on text without runs it makes the output longer.

## API
| Method / function | Returns |
|---|---|
| `StringBuilder$new()` | empty builder, capacity 16 |
| `append(s)`, `insert(i, s)`, `delete(start, end)`, `reverse()`, `clear()` | `NULL` (invisible); `tutorial_index_error` for bad positions |
| `char_at(i)` | one-character string |
| `length()`, `capacity()`, `to_string()` | integer, integer, string |
| `reverse_words(s)`, `rle_encode(s)`, `rle_decode(s)` | string; `tutorial_value_error` for invalid input |
| `is_anagram(a, b)` | `TRUE`/`FALSE` |
| `longest_common_prefix(strings)` | string; takes a character vector or a list of strings |

## Usage
```r
source("load_all.R")
sb <- StringBuilder$new()
sb$append("world"); sb$insert(0, "hello ")
sb$to_string()                          # "hello world"
sb$delete(0, 6); sb$to_string()         # "world"
reverse_words("  the sky  is blue ")    # "blue is sky the"
is_anagram("listen", "silent")          # TRUE
rle_encode("aaabcc")                    # "3a1b2c"
rle_decode("12x")                       # "xxxxxxxxxxxx"
longest_common_prefix(c("flower", "flow", "flight"))   # "fl"
```

## Common mistakes
* Checking the capacity only in `append`, not in `insert`.
* Treating `delete(start, end)` as inclusive of `end`.
* `reverse_words` keeping empty pieces, so the output has double spaces.
* `is_anagram` lower-casing or dropping spaces (the contract counts them).
* `rle_encode` omitting counts of 1 (then `"ab"` encodes to `"ab"` and cannot
  be decoded), or reading only one digit of a multi-digit count when decoding.
* In R: `nchar()` and `substr()` are vectorised, and `strsplit()` returns a
  list; these functions check that each argument is a single string first.

## How to run
[`string_builder.R`](string_builder.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/string/string_builder.R
```

## Related lessons
* [Trie](../trie/README.md) (prefix queries over many words),
  [dynamic array](../array/README.md) (the same doubling idea).
* [Valid palindrome](../../algorithms/twopointers/validpalindrome/README.md) and the
  string matching algorithms in `algorithms/stringmatching`.
