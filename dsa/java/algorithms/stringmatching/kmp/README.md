# Knuth-Morris-Pratt (`KnuthMorrisPratt`)

Linear-time string search. After a mismatch, the **prefix function** says how much of the
pattern is still matched, so the text pointer never moves backwards.

## How it works
**Prefix function** (`prefixFunction`): `pi[i]` = length of the longest *proper* prefix of
`pattern[0..i]` that is also a suffix of it (a "border"). `pi[0] = 0`.
1. `k` = current border length. For `i = 1 .. m-1`: while `k > 0` and
   `pattern[i] != pattern[k]`, fall back `k = pi[k-1]` (the next shorter border).
2. If `pattern[i] == pattern[k]`, `k++`. Set `pi[i] = k`.

`"ababaca"` → `[0, 0, 1, 2, 3, 0, 1]`.

**Search** (`kmpSearch`): the same loop with the text: `k` = number of pattern characters
matched so far. On mismatch fall back with `pi`; on a full match record `i - m + 1` and set
`k = pi[k-1]` (not 0), so overlapping matches are found.

## Complexity
| Function | Time | Space |
|---|---|---|
| `prefixFunction` | O(m) | O(m) |
| `kmpSearch` | O(n + m) | O(m) |

Each step either advances `k` by one or shrinks it, so the fall-backs are paid for by earlier
advances (amortised analysis).

## When to use it
- Guaranteed linear search, streaming text (it never looks back), repetitive data such as DNA.
- The prefix function alone answers "shortest period of a string" (`m - pi[m-1]`) and
  "longest prefix that is also a suffix".

## Usage
```java
import algorithms.stringmatching.kmp.KnuthMorrisPratt;

KnuthMorrisPratt.prefixFunction("abab");                    // [0, 0, 1, 2]
KnuthMorrisPratt.kmpSearch("ABABDABACDABABCABAB", "ABABCABAB"); // [10]
KnuthMorrisPratt.kmpSearch("aabaabaaab", "aabaa");          // [0, 3]
```
An empty pattern throws `IllegalArgumentException` (`prefixFunction("")` is just `[]`).

## Common mistakes
- Resetting `k` to 0 after a match: misses overlapping matches.
- Using the `pi[0] = -1` convention from some textbooks and leaking it into the output.
- Falling back with `if` instead of `while`.

## How to run
`KnuthMorrisPratt` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.stringmatching.kmp.KnuthMorrisPratt
# or, without make:
mvn -q compile && java -cp target/classes algorithms.stringmatching.kmp.KnuthMorrisPratt
```

## Related lessons
- [naive](../naive/README.md): the shared contract and the reference.
- [zalgorithm](../zalgorithm/README.md): another linear-time prefix-matching table.
