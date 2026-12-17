# Z-algorithm (`ZAlgorithm`)

`z[i]` = length of the longest common prefix of `s` and its suffix starting at `i`. By this
definition `z[0] = len(s)`. The Z-array gives linear-time pattern search.

## How it works
**Z-array** (`zArray`):
1. Keep the Z-box `[left, right)`: the rightmost window found so far that equals a prefix of `s`.
2. For `i` inside the box, `s[i..right)` mirrors `s[i-left..right-left)`, so start with
   `z[i] = min(right - i, z[i - left])` for free.
3. Extend by comparing `s[z[i]]` with `s[i + z[i]]`; if the match passes `right`, move the box.

`"aabxaab"` → `[7, 1, 0, 0, 3, 1, 0]`.

**Search** (`zSearch`): compute the Z-array of `pattern + text`; position `i >= m` starts a match
exactly when `z[i] >= m`; report `i - m`. The usual separator (`pattern + "$" + text`) is left
out because the text may contain `$`; without it a Z-value can exceed `m`, which is harmless
since only `>= m` is tested.

## Complexity
| Function | Time | Space |
|---|---|---|
| `zArray` | O(n) | O(n) |
| `zSearch` | O(n + m) | O(n + m) |

Every character comparison that succeeds moves `right` forward, so there are at most `n` of them.

## When to use it
- Pattern search, counting distinct substrings, string periods, and anything that needs
  "how much of the prefix matches here" for every position. Often simpler to get right than KMP.

## Usage
```java
import algorithms.stringmatching.zalgorithm.ZAlgorithm;

ZAlgorithm.zArray("aaaaa");          // [5, 4, 3, 2, 1]
ZAlgorithm.zSearch("banana", "a");   // [1, 3, 5]
```
An empty pattern throws `IllegalArgumentException` (`zArray("")` is just `[]`).

## Common mistakes
- The `z[0] = 0` convention (some texts use it; this contract says `len(s)`).
- A separator character that can also occur in the text.
- Forgetting the `min(right - i, …)` cap, which over-claims beyond what is known to match.

## How to run
`ZAlgorithm` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.stringmatching.zalgorithm.ZAlgorithm
# or, without make:
mvn -q compile && java -cp target/classes algorithms.stringmatching.zalgorithm.ZAlgorithm
```

## Related lessons
- [kmp](../kmp/README.md): the prefix function is the "suffix" twin of the Z-array.
- [naive](../naive/README.md): the shared search contract.
