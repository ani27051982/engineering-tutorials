# Remove duplicates from a sorted array (slow/fast pointers)

## What it is
Return a **new** list with each value of a **sorted** list kept once, in order.

```python
remove_duplicates(sorted_items: Sequence[int]) -> list[int]
```

## How it works
1. The *fast* pointer scans every element; the *slow* side is the output list.
2. Because the input is sorted, equal values are adjacent, so it is enough to
   compare each element with the **last kept** value.
3. Append the element only when it differs from the last kept value (or the
   output is still empty).

The classic in-place version writes `a[slow] = a[fast]` and returns `slow + 1`;
here the contract is "new list, input untouched".

## Complexity
O(n) time, O(n) space for the result (O(1) extra in the in-place variant).

## When to use it
* De-duplicating sorted data without a hash set (keeps order, no hashing needed).
* Unsorted data where order does not matter: `sorted(set(xs))`; where it does: `list(dict.fromkeys(xs))`.

## Usage
```python
from algorithms.twopointers.removeduplicates import remove_duplicates

data = [0, 0, 1, 1, 1, 2, 3, 3]
assert remove_duplicates(data) == [0, 1, 2, 3]
assert data == [0, 0, 1, 1, 1, 2, 3, 3]   # input untouched
```

## Common mistakes
* Using it on unsorted input: non-adjacent duplicates survive.
* Mutating the input when the contract promises a new list.
* Comparing with the previous *input* element instead of the last kept one (same result here, but wrong in the in-place variant once values are overwritten).

## How to run
Run the demo in `main()` at the end of `remove_duplicates.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.twopointers.removeduplicates.remove_duplicates
```
