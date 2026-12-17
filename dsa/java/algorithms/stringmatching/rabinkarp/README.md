# Rabin-Karp (`RabinKarp`)

String search by **hashing**: compare a rolling hash of every text window with the pattern's
hash, and only compare characters when the hashes agree.

## How it works
1. Hash (fixed so all six languages agree): `h = 0`; for each character
   `h = (h · 256 + code) mod 1_000_000_007`. `rabinKarpHash("ab") = 97 · 256 + 98 = 24930`.
2. Hash the pattern and the first window of the text.
3. Slide one step: remove the leaving character's contribution, `code(out) · high`, where
   `high = 256^(m-1) mod p`; multiply by 256; add the entering character:
   `h = ((h - code(out) · high) mod p · 256 + code(in)) mod p`.
   Java's `%` keeps the sign of the dividend, so the subtraction is normalised with `+ p`.
4. **A hash hit is only a candidate.** Different strings can have the same hash (`"cavsow"` and
   `"wxuuev"` both hash to 249489309), so verify the window character by character.

## Complexity
| Case | Time | Space |
|---|---|---|
| expected | O(n + m) | O(1) besides the output |
| worst (many collisions or matches) | O(n · m) | |

## When to use it
- Searching for many patterns of the same length at once (put their hashes in a set), plagiarism
  detection, finding repeated substrings (with binary search on the length).
- For one pattern KMP or Z give guaranteed linear time without probability.

## Usage
```java
import algorithms.stringmatching.rabinkarp.RabinKarp;

RabinKarp.rabinKarpHash("abc");                          // 6382179
RabinKarp.rabinKarpSearch("cavsowwxuuevcavsow", "wxuuev"); // [6] (hits at 0 and 12 are collisions)
```
An empty pattern throws `IllegalArgumentException`.

## Common mistakes
- Reporting hash hits without verifying them (`[0, 6, 12]` instead of `[6]`).
- A negative intermediate hash after the subtraction (`%` of a negative number).
- Overflow from `h · 256` when the modulus is too large for the integer type.

## How to run
`RabinKarp` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.stringmatching.rabinkarp.RabinKarp
# or, without make:
mvn -q compile && java -cp target/classes algorithms.stringmatching.rabinkarp.RabinKarp
```

## Related lessons
- [naive](../naive/README.md): what the verification step does for each candidate.
- [hashtable](../../../datastructures/hashtable/README.md): hashing and collisions in general.
