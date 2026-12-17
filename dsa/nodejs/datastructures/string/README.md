# Strings (`StringBuilder` and string functions)

JavaScript strings are **immutable**: every "change" makes a new string. This
lesson shows the data structure that makes text editing cheap (a growable
character buffer) and five classic linear-time string exercises.

| File | Exports |
|---|---|
| [`string-builder.js`](string-builder.js) | `StringBuilder`, `INITIAL_STRING_BUILDER_CAPACITY` |
| [`string-functions.js`](string-functions.js) | `reverseWords`, `isAnagram`, `rleEncode`, `rleDecode`, `longestCommonPrefix` |

## StringBuilder, step by step
1. Keep an array of characters with an explicit **capacity** (starts at 16) and a `length`.
2. Before adding `k` characters (append OR insert), if `length + k > capacity`, double the
   capacity until they fit and copy the characters over. Doubling makes appends amortized
   O(1) per character, like the dynamic array.
3. `insert(i, s)` shifts the tail right by `k` (from the end backwards, so nothing is
   overwritten), then writes `s`. `delete(start, end)` removes the half-open range
   `[start, end)` by shifting the tail left.
4. `reverse` swaps from both ends towards the middle; `clear` resets the length and keeps
   the capacity for reuse.

## The functions

| Function | Idea | Time |
|---|---|---|
| `reverseWords(s)` | split on `' '`, drop empty pieces (collapses repeated spaces), reverse, join with one space | O(n) |
| `isAnagram(a, b)` | one count table: +1 per char of `a`, -1 per char of `b`; never negative → anagram. Case-sensitive, spaces count | O(n) |
| `rleEncode(s)` | each run → count + char, counts of 1 included: `"aaabcc"` → `"3a1b2c"`. Digits in `s` are rejected | O(n) |
| `rleDecode(s)` | read a count `[1-9][0-9]*`, then one non-digit char, repeat. `"12a"` → 12 a's | O(output) |
| `longestCommonPrefix(xs)` | start with `xs[0]` and shorten it against each other string | O(total length) |

## Complexity (StringBuilder, `n` = length, `k` = argument length)

| Operation | Time |
|---|---|
| `append` | O(k) amortized |
| `insert`, `delete` | O(n + k) |
| `charAt`, `length`, `capacity`, `clear` | O(1) |
| `reverse`, `toString` | O(n) |

## When to use it
- Building a long string piece by piece, or editing in the middle (text editors use
  smarter relatives: gap buffers, ropes, piece tables).
- In everyday JavaScript, `parts.push(...)` then `parts.join('')` is the idiomatic builder;
  engines also optimise plain `+=` appends. The class here shows the mechanism.
- RLE suits data with long runs (simple images, genomes); on ordinary text it makes the output longer.

## API

| Method / function | Returns | Errors |
|---|---|---|
| `append(s)` | `undefined` | `TypeError` if `s` is not a string |
| `insert(i, s)` | `undefined` | `RangeError` unless `0 <= i <= length` |
| `delete(start, end)` | `undefined` | `RangeError` unless `0 <= start <= end <= length` |
| `charAt(i)` | one-character string | `RangeError` unless `0 <= i < length` |
| `reverse()`, `clear()` | `undefined` | |
| `length()`, `capacity()`, `toString()` | number, number, string | |
| `reverseWords(s)`, `longestCommonPrefix(xs)` | string | |
| `isAnagram(a, b)` | boolean | |
| `rleEncode(s)` | string | `RangeError` if `s` contains a digit |
| `rleDecode(s)` | string | `RangeError` on a malformed encoding |

## Usage

```js
import { StringBuilder, reverseWords, rleEncode, rleDecode } from './index.js';

const sb = new StringBuilder();
sb.append('world');
sb.insert(0, 'hello ');
sb.delete(0, 1);
sb.toString();                        // 'ello world'

reverseWords('  the sky  is blue ');  // 'blue is sky the'
rleEncode('aaabcc');                  // '3a1b2c'
rleDecode('12a1b');                   // 'aaaaaaaaaaaab'
```

## Common mistakes
- Checking the capacity only in `append`: `insert` must grow too.
- Shifting the tail left-to-right on insert: it overwrites characters before they are moved.
- `reverseWords` with `split(' ')` but without dropping empty strings keeps extra spaces.
- RLE that omits counts of 1 (`"3ab2c"`) or reads one digit per count (`"12a"` ≠ `"1"` + `"2a"`).
- `isAnagram` by sorting: correct, but O(n log n); a count table is O(n).

## How to run
`string-builder.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.
The same demo also exercises the string functions in `string-functions.js`.

```bash
cd dsa/nodejs
node datastructures/string/string-builder.js
```

## Related lessons
- [`../array`](../array/README.md): the doubling growth the builder reuses.
- [`../trie`](../trie/README.md): many strings sharing prefixes.
- [`../../algorithms/stringmatching`](../../algorithms/stringmatching/README.md): finding a pattern in a text.
- Regression bugs: `tests/regression/datastructures-string-bugs.test.js`.
