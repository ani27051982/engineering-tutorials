# Linear search (R)

File: [`linear_search.R`](linear_search.R) · function `linear_search(xs, target)`

## What it is
Check the elements one by one from the left until the target turns up.

## How it works
1. Start at the first element.
2. If it equals the target, return its 0-based position.
3. Otherwise move right; if the end is reached, return `-1`.

## Complexity
O(n) time (worst and average), O(1) extra space. Best case O(1) when the
target is first.

## When to use it
Unsorted data, tiny vectors, or a single search (sorting first costs
O(n log n), more than one O(n) scan).

## API
`linear_search(xs, target)`: first 0-based index of `target`, or `-1`.

## Usage
```r
source("load_all.R")
linear_search(c(4, 2, 7, 2), 2)   # 1
linear_search(c(4, 2, 7), 9)      # -1
```

## Common mistakes
* Returning R's 1-based position; this lesson's API is 0-based like the
  other five languages.
* Using `which(xs == target)[1]`: correct but returns `NA`, not `-1`, when
  nothing matches.

## How to run
[`linear_search.R`](linear_search.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript algorithms/searching/linearsearch/linear_search.R
```
