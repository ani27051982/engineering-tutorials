# Remove duplicates (R)

File: [`remove_duplicates.R`](remove_duplicates.R) · function `remove_duplicates(sorted)`

## What it is
Return the distinct values of a **sorted** vector, keeping their order.

## How it works
1. A slow **write** pointer marks the end of the distinct prefix (starts at
   the first element); a fast **read** pointer scans the rest.
2. When `a[read]` differs from `a[write]`, it is a new value: advance
   `write` and copy it there.
3. The first `write` elements are the answer. Sorting puts duplicates next
   to each other, which is why one comparison per element is enough.

## Complexity
O(n) time; O(1) extra space in languages that compact in place (R works on
its own copy of the argument, so the caller's vector never changes).

## When to use it
De-duplicating sorted data, merging sorted lists without repeats, as the
"slow/fast pointer" pattern for in-place filtering.

## API
`remove_duplicates(sorted)`: new numeric vector without repeats.

## Usage
```r
source("load_all.R")
remove_duplicates(c(0, 0, 1, 1, 1, 2, 2, 3))   # 0 1 2 3
```

## Common mistakes
* Using it on unsorted input: non-adjacent duplicates survive.
* Comparing with the previous *read* element instead of the last written one
  (works here, but breaks the in-place variants that allow k copies).
* In R, `unique()` does the job in one call; this lesson shows the technique.

## How to run
[`remove_duplicates.R`](remove_duplicates.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/twopointers/removeduplicates/remove_duplicates.R
```
