# Rabin-Karp (R)

File: [`rabin_karp.R`](rabin_karp.R) · functions `rabin_karp_hash(s)`, `rabin_karp_search(text, pattern)`

## What it is
String search by **rolling hash**: compare a number (the hash of each text
window) with the pattern's hash, and compare characters only when the
hashes agree.

## How it works
The hash is fixed so all six languages agree:
`h("") = 0`, `h = (h · 256 + code(ch)) mod 1,000,000,007` (Horner form).
1. Hash the pattern and the first `m` characters of the text.
2. For each window: if the hashes are equal, **verify** character by
   character (different strings can share a hash: `"cavsow"` and `"wxuuev"`
   do), then roll in O(1):
   `h = ((h − code(out) · high) mod p · 256 + code(in)) mod p`,
   `high = 256^(m−1) mod p`.
3. R's `%%` returns a value in `[0, p)` even for a negative left side; in
   C-like languages `%` can be negative and needs `+ p`.
R note: every intermediate value stays below 2^53, so doubles are exact.

## Complexity
| | Time | Space |
|---|---|---|
| `rabin_karp_hash` | O(n) | O(1) |
| `rabin_karp_search` | O(n + m) expected, O(n·m) worst (every window a hash hit) | O(1) |

## When to use it
Searching for many patterns of the same length at once (hash them all into a
set), plagiarism / duplicate detection on k-grams, 2-D pattern search.

## When not to
A single pattern with a worst-case guarantee: use [KMP](../kmp/README.md).
Never skip the verification step unless false positives are acceptable.

## API
* `rabin_karp_hash(s)`: the hash, a whole number in `[0, 1e9+7)`.
* `rabin_karp_search(text, pattern)`: every 0-based start position where `pattern` occurs,
ascending, **overlapping matches included**, as a numeric vector
(`numeric(0)` when there is none or the pattern is longer than the text).
`tutorial_value_error` for an empty pattern or non-string arguments.
All four search lessons share this contract and the same fixture cases.

## Usage
```r
source("load_all.R")
rabin_karp_hash("ab")                               # 24930 (97 * 256 + 98)
rabin_karp_search("cavsowwxuuevcavsow", "wxuuev")   # 6, not 0 6 12
```

## Common mistakes
* Reporting a hash hit without verifying it (`[0, 6, 12]` instead of `[6]`).
* A negative remainder after the subtraction (in Java, Go, JS, Rust).
* Overflow: `h · 256` needs 64-bit integers or exact doubles.

## How to run
[`rabin_karp.R`](rabin_karp.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/stringmatching/rabinkarp/rabin_karp.R
```

## Related lessons
* [naive](../naive/README.md): the verification step is a naive comparison.
* Hash table (datastructures/hashtable): the same hashing ideas.
