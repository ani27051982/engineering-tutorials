# Timsort (simplified)

## What it is
The hybrid of merge sort and insertion sort behind Python's `sorted()` and
Java's `Arrays.sort(Object[])`. It exploits **runs** that already exist in real
data. This version fixes `MIN_RUN = 32` and leaves out galloping (a speed-up
that never changes the output). Returns a **new** list.

```python
tim_sort(items: Sequence[C]) -> list[C]                              # C: ordered with <
tim_sort(items: Sequence[T], *, key: Callable[[T], C]) -> list[T]    # stable, by key
MIN_RUN = 32
```

## How it works
1. **Natural run.** From position `lo`, extend while the run is non-descending
   (`a[i] <= a[i+1]`), or while it is **strictly** descending (`a[i] > a[i+1]`);
   a strictly descending run is reversed in place. A run like `5, 5, 4` is
   cut after the second `5`, because reversing equal keys would break stability.
2. **Minimum length.** A run shorter than `min(MIN_RUN, remaining)` is extended
   to that length by **binary insertion sort**; the insertion point is the
   upper bound (after equal keys), again for stability.
3. **Run stack.** Push `(start, length)`. With lengths `…, W, Z, Y, X` (X on
   top), merge while `Z <= Y + X` or `W <= Z + Y` (merge Y with the smaller of
   Z and X), or `Y <= X` (merge Y and X). This keeps lengths growing like
   Fibonacci numbers down the stack: O(log n) runs, balanced merges.
   Checking `W` is the fix for the invariant bug found in 2015.
4. **Collapse.** When the input is used up, merge all remaining runs.
   Merging always takes the left run on ties.

## Complexity
| Best (sorted or reverse sorted) | Average | Worst | Extra space | Stable |
|---|---|---|---|---|
| O(n) (one run, no merge) | O(n log n) | O(n log n) | O(n) | yes |

## When to use it
* General-purpose sorting of real-world data, which is often partly sorted.
* Whenever you need a stable O(n log n) sort. In Python just call `sorted()`:
  it is this algorithm in C, with galloping and an adaptive MIN_RUN (since Python 3.11
  it picks which runs to merge by the powersort rule instead of step 3).

## Usage
```python
from algorithms.sorting.timsort import tim_sort

assert tim_sort(list(range(40)) + list(range(10, 0, -1))) == sorted(list(range(40)) + list(range(10, 0, -1)))
assert tim_sort([[5, "a"], [5, "b"], [4, "c"]], key=lambda r: r[0]) == [[4, "c"], [5, "a"], [5, "b"]]
```

## Common mistakes
* Reversing a non-strictly descending run: equal keys swap and stability is lost.
* Binary insertion at the lower bound (before equal keys): also unstable.
* Checking only the top three run lengths (the pre-2015 rule): a deep stack
  can violate the invariant, which crashed Java on crafted inputs. CPython had the
  same rule, but its run stack was large enough for any list that fits in memory.
* Taking the right element on ties when merging.

## How to run
Run the demo in `main()` at the end of `tim_sort.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.sorting.timsort.tim_sort
```

## Related lessons
[mergesort](../mergesort/README.md), [insertionsort](../insertionsort/README.md).
