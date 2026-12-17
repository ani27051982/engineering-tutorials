# Linear search

## What it is
Check every element in turn until one equals the target. Works on any sequence,
sorted or not.

```python
linear_search(items: Sequence[object], target: object) -> int   # first index or -1
```

## How it works
1. Walk the sequence from index 0 with `enumerate`.
2. Return the first index whose value `== target`.
3. If the loop ends without a match, return `-1`.

## Complexity
| Best | Average | Worst | Extra space |
|---|---|---|---|
| O(1) | O(n) | O(n) | O(1) |

## When to use it
* Unsorted data, or a single lookup (sorting first costs O(n log n)).
* Small collections, where it often beats binary search in practice.
* Values that support `==` but not `<`.
* Many lookups on the same data: sort once and use binary search, or build a `set`/`dict`.

## Usage
```python
from algorithms.searching.linearsearch import linear_search

assert linear_search([4, 2, 9, 2], 2) == 1   # first match
assert linear_search([4, 2, 9], 7) == -1
```

## Common mistakes
* Returning the last match instead of the first.
* Using `items.index(x)` and forgetting it raises `ValueError` instead of returning `-1`.
* Writing a linear scan inside a loop over the same data: O(n²) where a `set` gives O(n).

## How to run
Run the demo in `main()` at the end of `linear_search.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.searching.linearsearch.linear_search
```
