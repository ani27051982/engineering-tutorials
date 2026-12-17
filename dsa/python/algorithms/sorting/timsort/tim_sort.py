"""Simplified Timsort: natural runs, extended to MIN_RUN by binary insertion, merged on a run stack.

This is the algorithm behind Python's ``sorted()`` and Java's object sort, minus
"galloping" (a speed-up that never changes the output). Returns a NEW list; the
input is never mutated.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

from collections.abc import Callable, Sequence
from typing import Any, Protocol, TypeVar, overload


class Comparable(Protocol):
    """Anything that can be ordered with ``<`` (ints, floats, strings, tuples...).

    Each algorithm file repeats this small protocol on purpose, so that every
    lesson can be read on its own.
    """

    def __lt__(self, other: Any, /) -> bool:
        """Return ``self < other``."""
        ...


C = TypeVar("C", bound=Comparable)
T = TypeVar("T")

#: Minimum run length. CPython computes a value in 32..64 from n; a fixed 32
#: keeps the lesson simple and makes every language produce the same runs.
MIN_RUN = 32

_Key = Callable[[Any], Any]


@overload
def tim_sort(items: Sequence[C]) -> list[C]: ...
@overload
def tim_sort(items: Sequence[T], *, key: Callable[[T], Comparable]) -> list[T]: ...


def tim_sort(items: Sequence[Any], *, key: _Key | None = None) -> list[Any]:
    """Return a new list with ``items`` in ascending order (of ``key(item)`` if given), using Timsort.

    1. **Find a natural run** starting at ``lo``: non-descending
       (``a[i] <= a[i + 1]``) or STRICTLY descending (``a[i] > a[i + 1]``). A
       strictly descending run is reversed in place. Never reverse a run that
       merely does not ascend: reversing ``[5a, 5b]`` would swap equal keys.
    2. **Extend short runs**: a run shorter than ``min(MIN_RUN, remaining)`` is
       grown to that length with binary insertion sort, inserting AFTER equal
       keys (upper bound) to stay stable.
    3. **Merge on a stack**: push ``(start, length)`` and merge neighbouring runs
       (the left run wins ties) until the invariants hold again; at the end
       merge everything that is left. See :func:`_merge_collapse`.

    Real data is often partly sorted, so runs are long: on sorted (or reverse
    sorted) input there is a single run and no merge at all.

    Complexity: O(n log n) worst, O(n) on already sorted input; O(n) extra
    space for merging. Stable.
    """
    sort_key: _Key = key if key is not None else _identity
    a = list(items)
    n = len(a)
    runs: list[tuple[int, int]] = []  # stack of (start, length), left to right
    lo = 0
    while lo < n:
        hi = _natural_run_end(a, lo, sort_key)
        forced = min(lo + MIN_RUN, n)
        if hi < forced:
            _binary_insertion_sort(a, lo, hi, forced, sort_key)
            hi = forced
        runs.append((lo, hi - lo))
        _merge_collapse(a, runs, sort_key)
        lo = hi
    # Force-collapse: merge the remaining runs, always Y with its smaller neighbour.
    while len(runs) > 1:
        k = len(runs) - 2
        if k > 0 and runs[k - 1][1] < runs[k + 1][1]:
            k -= 1
        _merge_at(a, runs, k, sort_key)
    return a


def _natural_run_end(a: list[Any], lo: int, key: _Key) -> int:
    """Return ``hi`` such that ``a[lo:hi]`` is a natural run, reversing it first if strictly descending."""
    hi = lo + 1
    if hi == len(a):
        return hi
    if key(a[hi]) < key(a[lo]):
        # Strictly descending: equal neighbours end the run, so reversing is stable.
        while hi + 1 < len(a) and key(a[hi + 1]) < key(a[hi]):
            hi += 1
        a[lo:hi + 1] = a[lo:hi + 1][::-1]
    else:
        while hi + 1 < len(a) and not key(a[hi + 1]) < key(a[hi]):
            hi += 1
    return hi + 1


def _binary_insertion_sort(a: list[Any], lo: int, start: int, hi: int, key: _Key) -> None:
    """``a[lo:start]`` is sorted; insert ``a[start]``, ..., ``a[hi - 1]`` into it one by one.

    The insertion point is found by binary search for the UPPER bound (first
    key strictly greater), so an element lands after its equals: stable.
    """
    for i in range(start, hi):
        current = a[i]
        left, right = lo, i
        while left < right:
            mid = (left + right) // 2
            if key(current) < key(a[mid]):
                right = mid
            else:
                left = mid + 1
        a[left + 1:i + 1] = a[left:i]  # shift the tail right by one
        a[left] = current


def _merge_collapse(a: list[Any], runs: list[tuple[int, int]], key: _Key) -> None:
    """Merge runs on top of the stack until the Timsort invariants hold.

    With run lengths ``..., W, Z, Y, X`` (``X`` on top) the invariants are
    ``Z > Y + X``, ``W > Z + Y`` and ``Y > X``: lengths grow at least like the
    Fibonacci numbers going down the stack, so the stack stays O(log n) deep and
    merges stay balanced. Checking ``W`` as well is the 2015 fix: the original
    rule only looked at the top three runs and could leave a deeper violation.
    """
    while len(runs) > 1:
        k = len(runs) - 2  # index of Y; X is k + 1
        y, x = runs[k][1], runs[k + 1][1]
        z = runs[k - 1][1] if k > 0 else None
        w = runs[k - 2][1] if k > 1 else None
        if (z is not None and z <= y + x) or (w is not None and z is not None and w <= z + y):
            if z is not None and z < x:
                k -= 1  # merge Z with Y instead of Y with X: merge Y with the smaller neighbour
            _merge_at(a, runs, k, key)
        elif y <= x:
            _merge_at(a, runs, k, key)
        else:
            break


def _merge_at(a: list[Any], runs: list[tuple[int, int]], i: int, key: _Key) -> None:
    """Merge stack runs ``i`` and ``i + 1`` (adjacent in ``a``) into one run."""
    start1, len1 = runs[i]
    start2, len2 = runs[i + 1]
    left, right = a[start1:start2], a[start2:start2 + len2]
    merged: list[Any] = []
    p = q = 0
    while p < len(left) and q < len(right):
        # Take from the right only if strictly smaller: ties go left (stability).
        if key(right[q]) < key(left[p]):
            merged.append(right[q])
            q += 1
        else:
            merged.append(left[p])
            p += 1
    merged.extend(left[p:])
    merged.extend(right[q:])
    a[start1:start2 + len2] = merged
    runs[i] = (start1, len1 + len2)
    del runs[i + 1]


def _identity(value: Any) -> Any:
    """Return ``value`` unchanged (the default sort key)."""
    return value


def main() -> None:
    """Sort with Timsort: natural runs, stability with a key, a large input, then a type error.

    Run from ``dsa/python``::

        python3 -m algorithms.sorting.timsort.tim_sort
    """
    print("== Timsort ==")
    numbers = [5, 2, 9, 1, 5, 6]
    # Shorter than MIN_RUN: the first natural run ([5]) is extended by binary insertion sort.
    print(f"tim_sort({numbers}) -> {tim_sort(numbers)}")
    # A strictly descending run is reversed in place, so reverse-sorted input is ONE run, no merges.
    descending = list(range(100, 0, -1))
    print(f"tim_sort(100 down to 1)[:5] -> {tim_sort(descending)[:5]}")
    people = [("ann", 30), ("bob", 25), ("cy", 30), ("di", 25)]
    print(f"tim_sort(people, key=age) -> {tim_sort(people, key=lambda p: p[1])}")
    # Unordered input longer than MIN_RUN becomes several runs of MIN_RUN, merged on the run stack.
    mixed = [(i * 37) % 101 for i in range(100)]
    print(f"tim_sort(100 numbers, MIN_RUN={MIN_RUN}) == sorted() -> {tim_sort(mixed) == sorted(mixed)}")
    print(f"tim_sort([]) -> {tim_sort([])}")
    try:
        tim_sort([3, "a", 1])  # type: ignore[type-var]
    except TypeError as error:
        print(f"tim_sort([3, 'a', 1]) -> error: {error}")


if __name__ == "__main__":
    main()
