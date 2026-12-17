# Manacher's algorithm (`Manacher`)

The longest palindromic substring in **linear** time; the leftmost one if several are equally
long; `""` for `""`. Case-sensitive (`"Aa"` → `"A"`).

## How it works
1. Insert separators: `s = "abba"` becomes `t = "#a#b#b#a#"`. Now every palindrome, odd or
   even, has a centre in `t` (`"bb"` is centred on the `#` between the b's).
2. `p[i]` = radius of the longest palindrome in `t` centred at `i`. That radius equals the
   palindrome's length in `s`, and it starts at `(i - p[i]) / 2` in `s`.
3. Keep the palindrome that reaches furthest right, centre `center`, right edge `right`. For
   `i < right`, its mirror `2·center - i` already knows a radius, and inside the big palindrome
   the two sides are mirror images: start with `p[i] = min(right - i, p[mirror])`.
4. Expand from there by direct comparison; if the palindrome now passes `right`, it becomes the
   new rightmost one.
5. Return the largest radius; on equal length, the smallest start.

## Complexity
| Time | Space |
|---|---|
| O(n) (each successful expansion moves `right`) | O(n) |

The simpler "expand around each of the 2n - 1 centres" is O(n²) and fine for short strings.

## When to use it
- Longest palindromic substring, counting all palindromic substrings (sum of `(p[i] + 1) / 2`),
  palindromic factorisations.
- Not for palindromic *subsequences* (that is an LCS-style DP).

## Usage
```java
import algorithms.stringmatching.manacher.Manacher;

Manacher.manacher("babad");            // "bab" (leftmost of "bab" / "aba")
Manacher.manacher("cbbd");             // "bb"
Manacher.manacher("forgeeksskeegfor"); // "geeksskeeg"
```
There are no error cases.

## Common mistakes
- Only odd-length centres (misses `"bb"` in `"cbbd"`).
- Picking the rightmost palindrome on ties (`"aba"` instead of `"bab"`).
- Wrong start index when mapping back from `t` to `s`.

## How to run
`Manacher` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.stringmatching.manacher.Manacher
# or, without make:
mvn -q compile && java -cp target/classes algorithms.stringmatching.manacher.Manacher
```

## Related lessons
- [zalgorithm](../zalgorithm/README.md): the same "reuse what the box already proved" idea.
- [validpalindrome](../../twopointers/validpalindrome/README.md): checking one palindrome with two pointers.
