# Insertion sort

## What it is
Sorts by growing a sorted prefix one element at a time, the way most people sort
a hand of cards. Returns a **new** list; the input is never mutated.

```python
insertion_sort(items: Sequence[C]) -> list[C]   # C: anything ordered with <
insertion_sort(items: Sequence[T], *, key: Callable[[T], C]) -> list[T]
```

`key` works like the `key` of `sorted()`: only `key(item)` is compared. Because the
sort is stable, `insertion_sort(records, key=lambda r: r[0])` keeps records with
equal keys in their input order (the shared `stability_cases` fixtures check this).

## How it works
1. Copy the input into `out`. The one-element prefix `out[0:1]` is trivially sorted.
2. For `i = 1, 2, ...`: remember `current = out[i]`.
3. Walk `j` left from `i - 1`, shifting every element **strictly greater** than
   `current` one slot to the right.
4. Drop `current` into the gap at `j + 1`. Now `out[0:i+1]` is sorted (the invariant).

## Complexity
| Best (already sorted) | Average | Worst (reversed) | Extra space | Stable |
|---|---|---|---|---|
| O(n) | O(n²) | O(n²) | O(1) beyond the copy | yes |

## When to use it
* Tiny inputs (real-world hybrid sorts such as Timsort switch to it below ~16-64 elements).
* Nearly sorted data: each element moves only a few places, so it runs close to O(n).
* Online sorting: elements arrive one at a time and the prefix must stay sorted.
* Not for large random inputs: use merge sort, quick sort or `sorted()`.

## Usage
```python
from algorithms.sorting.insertionsort import insertion_sort

data = [5, 2, 4, 2]
assert insertion_sort(data) == [2, 2, 4, 5]
assert data == [5, 2, 4, 2]   # input untouched
assert insertion_sort([[2, "b"], [1, "x"], [2, "a"]], key=lambda r: r[0]) == [[1, "x"], [2, "b"], [2, "a"]]
```

## Common mistakes
* Comparing whole records instead of `key(record)`: ties are then broken by the tag and the order of equal keys changes.
* Shifting while `current <= out[j]`: equal elements then jump over each other and stability is lost.
* Swapping at every step instead of shifting and writing once: correct but about 3x the writes.
* Forgetting the `j >= 0` bound and reading `out[-1]` (Python silently wraps around).

## How to run
Run the demo in `main()` at the end of `insertion_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.insertionsort.insertion_sort
```
