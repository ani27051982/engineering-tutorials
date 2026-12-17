# Rabin-Karp

## What it is
String search by hashing: compare the hash of every text window with the pattern's hash,
and only compare characters when the hashes agree. A **rolling hash** updates the window
hash in O(1) per step.

```python
rabin_karp_hash(s: str) -> int
rabin_karp_search(text: str, pattern: str) -> list[int]   # all starts, overlapping included
```

`rabin_karp_search` raises `ValueError` for an empty pattern.

## How it works
1. The hash (fixed so every language agrees): `h = 0`; for each character
   `h = (h * 256 + code(ch)) mod 1_000_000_007`. `"" → 0`.
   This reads the string as a base-256 number, reduced modulo a prime.
2. Hash the pattern and the first window of the text.
3. Slide: the leaving character contributed `code(out) · 256^(m-1)`. Remove it, shift
   by multiplying by 256, add the entering character:
   `h = ((h - code(out) * high) mod p * 256 + code(in)) mod p`, `high = 256^(m-1) mod p`.
4. When the window hash equals the pattern hash, **verify** the window character by
   character. Different strings can share a hash; the fixture includes two 6-letter
   strings that collide.

## Complexity
O(n + m) expected; O(n · m) worst case when many windows hit (all matches, or
deliberate collisions). O(1) extra space.

## When to use it
* Many patterns of the same length at once: put their hashes in a set.
* Plagiarism / duplicate detection, finding repeated substrings (with binary search on length).
* 2-D pattern search (hash rows, then columns).
* Not for adversarial input with a fixed public modulus; randomise the base or use KMP.

## Usage
```python
from algorithms.stringmatching.rabinkarp import rabin_karp_hash, rabin_karp_search

assert rabin_karp_hash("") == 0
assert rabin_karp_hash("ab") == 97 * 256 + 98
assert rabin_karp_search("abracadabra", "abra") == [0, 7]
```

## Common mistakes
* Reporting a hash hit without verifying it: collisions become false matches.
* A negative result after the subtraction in languages where `%` keeps the sign
  (Java, Go, JS, Rust); add the modulus. (Python's `%` is already non-negative.)
* Overflow in `h * 256` with 32-bit integers; this modulus needs 64-bit or exact doubles.
* Recomputing `256^(m-1)` for every window.

## How to run
Run the demo in `main()` at the end of `rabin_karp.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.stringmatching.rabinkarp.rabin_karp
```

## Related lessons
[Naive search](../naive/README.md), [KMP](../kmp/README.md),
[fast power](../../math/fastpower/README.md) (computing `256^(m-1) mod p`).
