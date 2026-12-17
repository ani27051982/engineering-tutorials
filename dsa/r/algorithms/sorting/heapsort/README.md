# Heap sort (R)

File: [`heap_sort.R`](heap_sort.R) · function `heap_sort(xs)`

## What it is
Turn the vector into a max-heap in place, then repeatedly swap the maximum
(the root) to the end of the vector and shrink the heap by one.

## How it works
1. **Heapify**: for every internal node from the last one up to the root,
   sift it down until both children are smaller. This builds a max-heap in
   O(n). In a 1-based vector the children of `i` are `2i` and `2i + 1`.
2. Swap position 1 (the maximum) with the last heap position; that element
   is now in its final place.
3. Sift the new root down within the shrunken heap.
4. Repeat steps 2-3 until the heap has one element.

## Complexity
| Best | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n log n) | O(n log n) | O(n log n) | O(1) | no |

## When to use it
When you need a guaranteed O(n log n) with O(1) extra memory (embedded
systems, introsort's fallback when quick sort recurses too deep). Usually
slower than quick sort in practice because it jumps around memory.

## API
`heap_sort(xs)`: new ascending numeric vector.

## Usage
```r
source("load_all.R")
heap_sort(c(4, 10, 3, 5, 1))   # 1 3 4 5 10
```

## Common mistakes
* 0-based child formulas (`2i + 1`, `2i + 2`) on a 1-based R vector.
* Sifting down over the whole vector instead of only the heap part `1..end`.
* Building the heap by sifting UP every element: still correct, but O(n log n)
  instead of O(n).

## How to run
[`heap_sort.R`](heap_sort.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/sorting/heapsort/heap_sort.R
```
