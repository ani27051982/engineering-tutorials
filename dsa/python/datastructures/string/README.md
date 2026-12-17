# Strings (`StringBuilder`, `reverse_words`, `is_anagram`, `rle_encode`, `rle_decode`, `longest_common_prefix`)

## What it is
Python strings are **immutable**: every "change" builds a new string. This lesson
shows the mutable buffer that languages use to build strings efficiently, and five
classic string exercises, each with its well-known trap.

* `string_builder.py`: `StringBuilder`, a growable character buffer like Java's.
* `string_functions.py`: the functions.

## How it works
### StringBuilder
Characters live in an array with an explicit **capacity** (starts at 16). When an
operation needs room for `length + k` characters, the capacity **doubles repeatedly**
until it fits (exactly the [dynamic array](../array/README.md) idea), so appending n
characters costs O(n) in total instead of O(n^2) for repeated `s += t`. Insert and
delete shift the tail; both `append` AND `insert` must check the capacity. The capacity
never shrinks and `clear` keeps it.

### The functions
* **reverse_words(s)**: split on the space character only, drop the empty pieces that
  repeated spaces produce, reverse, join with single spaces: `"  a   b " -> "b a"`.
* **is_anagram(a, b)**: one count table, +1 for each character of `a`, -1 for `b`; any
  negative count means no. O(n) instead of sorting. Case-sensitive; spaces count.
* **rle_encode(s)**: every run becomes count + character, counts of 1 included:
  `"aaabcc" -> "3a1b2c"`, twelve a's -> `"12a"`. Input with digits is rejected (the
  output could not be decoded).
* **rle_decode(s)**: read a count (`[1-9][0-9]*`, so multi-digit counts work), then one
  character, repeat. Missing count, `0`, leading zero or trailing digits are errors.
* **longest_common_prefix(strings)**: compare column by column against the first string,
  stop at the first mismatch or the end of the shortest string.

## Complexity
| Operation | Time |
|---|---|
| `append(text)` | amortised O(k) for k characters |
| `insert`, `delete` | O(n) |
| `char_at`, `length`, `capacity` | O(1) |
| `reverse`, `to_string`, `clear` | O(n) |
| `reverse_words`, `is_anagram`, `rle_encode` | O(n) |
| `rle_decode` | O(length of the output) |
| `longest_common_prefix` | O(total characters) |

## API
| Call | Returns | Errors |
|---|---|---|
| `StringBuilder()` | empty builder, capacity 16 | |
| `append(s)` | `None` | |
| `insert(i, s)` | `None`, inserted before index `i` (`i == length` appends) | `IndexError` unless `0 <= i <= length` |
| `delete(start, end)` | `None`, removes `[start, end)` | `IndexError` unless `0 <= start <= end <= length` |
| `char_at(i)` | one-character `str` | `IndexError` |
| `reverse()`, `clear()` | `None` | |
| `length()`, `capacity()`, `to_string()` | | |
| `reverse_words(s)` | `str` | |
| `is_anagram(a, b)` | `bool` | |
| `rle_encode(s)` | `str` | `ValueError` if `s` has a digit |
| `rle_decode(s)` | `str` | `ValueError` on malformed input |
| `longest_common_prefix(strings)` | `str` (`""` for `[]`) | |

## When to use it
* A builder whenever a string is assembled from many pieces in a loop (in Python:
  `"".join(pieces)` or `io.StringIO`).
* RLE for data with long runs (bitmaps, simple image formats); it doubles the size of
  data without runs. Count tables for anagram and frequency questions.

## Usage
```python
from datastructures.string import (
    StringBuilder, is_anagram, longest_common_prefix, reverse_words, rle_decode, rle_encode,
)

sb = StringBuilder()
sb.append("world")
sb.insert(0, "hello ")
sb.delete(5, 6)
assert sb.to_string() == "helloworld" and sb.capacity() == 16

assert reverse_words("  the sky   is blue ") == "blue is sky the"
assert is_anagram("listen", "silent") and not is_anagram("Listen", "silent")
assert rle_encode("aaabcc") == "3a1b2c" and rle_decode("12a") == "a" * 12
assert longest_common_prefix(["flower", "flow", "flight"]) == "fl"
```

## Common mistakes
* Checking the capacity on `append` but not on `insert`.
* Growing once by doubling when the text needs more than twice the capacity.
* `s.split(" ")` without dropping empty strings (multiple spaces), or `s.split()`,
  which also splits on tabs.
* RLE: skipping counts of 1, or reading only one digit of a count.
* Case-insensitive or space-ignoring anagram checks when the task says otherwise.

## How to run
Run the demo in `main()` at the end of `string_builder.py`; it prints each step of the lesson, the string functions included. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.string.string_builder
```

## Related lessons
[array](../array/README.md) (doubling growth), [trie](../trie/README.md),
[hashtable](../hashtable/README.md) (count tables), [validpalindrome](../../algorithms/twopointers/validpalindrome/README.md).
