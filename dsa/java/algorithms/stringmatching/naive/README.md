# Naive string search (`NaiveSearch`)

Finds every position where a pattern occurs in a text by trying every alignment. All the
string-search lessons share one contract: `search(text, pattern)` returns every 0-based start
index in ascending order, **overlapping matches included**; a pattern longer than the text
gives `[]`; an **empty pattern is an error**.

## How it works
1. For each start `i = 0 .. n - m` (inclusive):
2. compare `text[i + j]` with `pattern[j]` for `j = 0, 1, …`, stopping at the first mismatch;
3. if all `m` characters matched, record `i`.

## Complexity
| Time | Space |
|---|---|
| O(n · m) worst case (`"aaa…ab"` in `"aaaa…"`), close to O(n) on ordinary text | O(1) besides the output |

## When to use it
- Short patterns and texts, or as the obviously-correct reference to test faster algorithms.
  Java's `String.indexOf` is essentially this, heavily optimised.
- For long or repetitive inputs use [kmp](../kmp/README.md) or [zalgorithm](../zalgorithm/README.md);
  for many patterns at once, Aho-Corasick.

## Usage
```java
import algorithms.stringmatching.naive.NaiveSearch;

NaiveSearch.naiveSearch("aaaaa", "aa");          // [0, 1, 2, 3]
NaiveSearch.naiveSearch("abracadabra", "abra");  // [0, 7]
```
An empty pattern throws `IllegalArgumentException`.

## Common mistakes
- Loop bound `i < n - m`, missing the last alignment (`"same"` in `"same"`).
- Skipping ahead by `m` after a match, which misses overlapping matches.

## How to run
`NaiveSearch` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.stringmatching.naive.NaiveSearch
# or, without make:
mvn -q compile && java -cp target/classes algorithms.stringmatching.naive.NaiveSearch
```

## Related lessons
- [kmp](../kmp/README.md), [rabinkarp](../rabinkarp/README.md), [zalgorithm](../zalgorithm/README.md):
  the same contract in linear (expected) time.
