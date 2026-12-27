# Strings (`TextBuilder`, `StringFunctions`)

Java `String`s are immutable: every "change" makes a new string. This lesson has two parts:
**`TextBuilder`**, a growable character buffer (a teaching version of `java.lang.StringBuilder`),
and **`StringFunctions`**, five classic exercises that each show a reusable pattern.

## TextBuilder: how it works
A `char[]` with spare room at the end plus a `length`.
1. Capacity starts at 16. Before `append` **or** `insert` adds k characters, if
   `length + k > capacity` the capacity doubles (repeatedly) until the text fits. Doubling makes
   appends amortised O(k); building a string with `s = s + piece` in a loop is O(n²) instead.
2. `insert(i, s)` shifts the tail right with `System.arraycopy` to open a gap; `delete(start,
   end)` shifts it left to close the half-open range `[start, end)`.
3. `reverse` swaps from both ends inwards; `clear` resets `length` and keeps the capacity.

## StringFunctions
| Function | Pattern | Rule |
|---|---|---|
| `reverseWords(s)` | hand-written tokenizer | words = maximal runs of non-`' '` characters; output joined by single spaces, no leading/trailing spaces |
| `isAnagram(a, b)` | count table | same characters with the same multiplicities; case-sensitive, spaces and punctuation count; O(n) instead of sorting |
| `rleEncode(s)` | run detection | each run as count + character, counts of 1 included: `"aaabcc"` → `"3a1b2c"`; a digit in `s` is an error |
| `rleDecode(s)` | small parser | grammar `([1-9][0-9]* non-digit)*`: multi-digit counts, `"2a1a"` → `"aaa"`; missing count, 0, leading zero or trailing digits are errors |
| `longestCommonPrefix(list)` | vertical scan | compare column by column, stop at the first mismatch or the shortest string; `[]` → `""` |

## Complexity
| Operation | Time |
|---|---|
| `append` | amortised O(k) |
| `insert`, `delete` | O(n + k) |
| `charAt`, `length`, `capacity`, `clear` | O(1) |
| `reverse`, `toString` | O(n) |
| `reverseWords`, `isAnagram`, `rleEncode` | O(n) |
| `rleDecode` | O(output length) |
| `longestCommonPrefix` | O(characters compared) ≤ O(total length) |

## When to use it
- Building strings piece by piece (loops, parsers, code generators): a builder. In production use
  `StringBuilder` (single thread) or `StringJoiner`/`String.join`.
- RLE suits data with long runs (simple images, genomic runs); on ordinary text it makes things
  longer.

## API
| Method | Behaviour |
|---|---|
| `append(s)`, `insert(i, s)`, `delete(start, end)` | `IndexOutOfBoundsException` unless `0 ≤ i ≤ length`, `0 ≤ start ≤ end ≤ length` |
| `charAt(i)` | `IndexOutOfBoundsException` unless `0 ≤ i < length` |
| `newCapacity(current, needed)` | static, the growth rule; `OutOfMemoryError` if `needed > MAX_CAPACITY` |
| `reverse()`, `clear()`, `length()`, `capacity()`, `toString()` | |
| `StringFunctions.*` | static; RLE errors are `IllegalArgumentException` |

## Usage
```java
TextBuilder b = new TextBuilder();
b.append("world");
b.insert(0, "hello ");
b.toString();                                   // "hello world"

StringFunctions.reverseWords("  the sky  is blue ");  // "blue is sky the"
StringFunctions.isAnagram("listen", "silent");        // true
StringFunctions.rleEncode("aaabcc");                  // "3a1b2c"
StringFunctions.rleDecode("12a");                     // "aaaaaaaaaaaa"
StringFunctions.longestCommonPrefix(List.of("flower", "flow", "flight"));  // "fl"
```

## Common mistakes
- Checking for growth only in `append`, so a long `insert` overflows the buffer.
- Doubling an `int` without a limit. 2^30 doubled is −2^31, doubled again it is 0, and 0 never reaches
  the length you need, so the loop runs for ever: a text of a little over 1,073,741,824 characters
  freezes the program instead of failing. `newCapacity` doubles a `long`, stops at `MAX_CAPACITY` and
  throws `OutOfMemoryError` above it, as `StringBuilder` does. It is a function of its own, so the
  tests check the limit without a 2 GB buffer.
- `s.split(" ")` keeps empty strings between repeated spaces (and `split` takes a regex).
- RLE: dropping counts of 1 ("3ab2c" is ambiguous), reading only one digit per count, accepting
  `"0a"` or `"03a"`, or accepting trailing digits.
- Anagram check with `toLowerCase()` or stripped spaces when the rule says case and spaces count.
- `longestCommonPrefix` indexing past the end of a shorter string.

## How to run
`TextBuilder` has a `main` that demonstrates this lesson (it covers `StringFunctions` too) and
prints each step. From the repository root:
```bash
cd dsa/java
make run CLASS=datastructures.string.TextBuilder
# or, without make:
mvn -q compile && java -cp target/classes datastructures.string.TextBuilder
```

## Related lessons
[array](../array/README.md) (the same doubling growth), [trie](../trie/README.md) (prefixes),
[stringmatching](../../algorithms/stringmatching/README.md),
[validpalindrome](../../algorithms/twopointers/validpalindrome/README.md).
