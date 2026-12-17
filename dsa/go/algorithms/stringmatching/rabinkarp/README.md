# Rabin-Karp (rolling hash) (Go)

Package `tutorials/dsa/algorithms/stringmatching/rabinkarp`, file `rabin_karp.go`.

## How to run

The demo runs the lesson's code on small inputs and prints each step, the
edge cases and, where the API can fail, the error it returns. Go cannot put a
runnable `main` in a library package, so the demo is `demo/main.go`, a small
`package main` next to the lesson. Run it from the language folder:

```bash
cd dsa/go
go run ./algorithms/stringmatching/rabinkarp/demo
```

## What it is

String matching with hashing: compare a number (the hash of each text
window) with the pattern's hash, and only compare characters when the two
numbers agree. The window hash is updated in O(1) as it slides. Search
contract: see the [naive lesson](../naive/README.md).

## How it works

1. Hash (identical in every language of the tutorial):
   `h = (h * 256 + byte) mod 1_000_000_007` for each byte, `h("") = 0`.
2. `high = 256^(m-1) mod p`, the weight of a window's first byte.
3. Hash the pattern and the first window.
4. For each window: if the hashes are equal, **verify** the bytes; then
   roll: `h = ((h - out * high) mod p * 256 + in) mod p`, normalising the
   subtraction back into `[0, p)` (Go's `%` can return a negative number).

`"cavsow"` and `"wxuuev"` have the same hash (249489309): without step 4's
verification, searching `"wxuuev"` in `"cavsowwxuuevcavsow"` would report
`[0, 6, 12]` instead of `[6]`. `RabinKarpCandidates` shows exactly that.

## Complexity

| | Time | Space |
|---|---|---|
| `RabinKarpHash` | O(m) | O(1) |
| `RabinKarpSearch` | O(n + m) expected, O(n * m) worst | O(1) |

## When to use it

Searching for **many patterns of the same length** at once (hash them all
into a set), plagiarism detection, finding repeated substrings (with binary
search on the length). For a single pattern, KMP or Z give a worst-case
guarantee.

## API

```go
const Base, Mod int64 = 256, 1_000_000_007
func RabinKarpHash(s string) int64
func RabinKarpSearch(text, pattern string) ([]int, error)     // ErrEmptyPattern
func RabinKarpCandidates(text, pattern string) ([]int, error) // hash hits, unverified
```

## Usage

```go
rabinkarp.RabinKarpSearch("abracadabra", "abra") // [0 7]
```

## Common mistakes

* **No verification** of hash hits: collisions become false matches.
* **Negative modulo** after the subtraction in Go/Java/C/JS/Rust.
* **Overflow** in `h * Base` with a bigger modulus or 32-bit integers.

## Related lessons

* [Naive](../naive/README.md), [KMP](../kmp/README.md), [Z-algorithm](../zalgorithm/README.md)
* [Fast power](../../math/fastpower/README.md): computing `256^(m-1) mod p` in O(log m).
