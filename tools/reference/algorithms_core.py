"""Reference implementations: sorting, searching and the graph algorithm categories.

Part of the DSA expansion (see ``expansion-catalogue``): this module covers

* ``algorithms/sorting``              11 sorts
* ``algorithms/searching``            linear, binary (+ lower_bound, search_rotated), jump,
                                      interpolation, exponential, ternary, binary search on the answer
* ``algorithms/graphtraversal``       bfs, dfs, cycle detection, connected components, bipartite check
* ``algorithms/shortestpath``         dijkstra, bellman-ford, floyd-warshall, A* on a grid
* ``algorithms/minimumspanningtree``  kruskal, prim
* ``algorithms/graphordering``        topological sort (Kahn and DFS), Kosaraju, Tarjan

Every function is written for clarity, not speed: these are the answers the six
language implementations are compared against, so each one should be easy to
audit by eye. The implementer contract (tie-breaks, error cases, how fixtures
are compared) lives in ``spec/algorithms_core.md``; the docstrings below repeat
the decisions that affect outputs.

Errors are raised as ``ValueError`` (bad input) and recorded in fixtures as the
string ``"error"``.

``extend(files)`` adds NEW top-level keys to ``algorithms/sorting.json`` and
``algorithms/searching.json`` and creates four NEW graph files. It never changes
an existing key (``build_dsa()`` checks that).

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import copy
import heapq
from collections import deque
from itertools import combinations
from typing import Callable, Sequence

ERROR = "error"


def _attempt(fn: Callable, *args):
    """Run ``fn(*args)``; a ``ValueError``/``IndexError`` becomes the fixture string ``"error"``."""
    try:
        return fn(*args)
    except (ValueError, IndexError):
        return ERROR


def _lcg(seed: int, count: int, low: int, high: int) -> list[int]:
    """Deterministic pseudo-random integers in ``[low, high]`` (classic ANSI C LCG).

    Only used to *build* fixture inputs; the values are written literally into the
    JSON, so implementers never need to reproduce this generator.
    """
    out, x = [], seed
    for _ in range(count):
        x = (x * 1103515245 + 12345) % (2 ** 31)
        upper = x >> 8  # the low bits of an LCG are weak, keep the top 23 bits
        x = (x * 1103515245 + 12345) % (2 ** 31)
        out.append(low + (upper * 2 ** 23 + (x >> 8)) % (high - low + 1))  # 46 random bits
    return out


# ==========================================================================
# Sorting
# ==========================================================================
# Every sort returns a NEW ascending list and leaves its input untouched.
# ``key`` lets the same code sort plain integers (identity key) and the
# ``[key, tag]`` records used by the stability fixtures (key = record[0]).
# Only ``<`` on keys is used by the comparison sorts, which is what makes the
# stable ones stable: equal keys are never "less than" each other, so they are
# never swapped past each other.

def _identity(x):
    return x


def bubble_sort(items: Sequence, key: Callable = _identity) -> list:
    """Repeatedly swap adjacent out-of-order neighbours. STABLE.

    After pass ``p`` the largest ``p`` keys sit in their final places, so each
    pass can stop one earlier. If a pass makes no swap the list is sorted and we
    stop (best case O(n) on sorted input).
    Complexity: O(n^2) time worst/average, O(n) best, O(1) extra space.
    """
    a = list(items)
    for end in range(len(a) - 1, 0, -1):
        swapped = False
        for i in range(end):
            if key(a[i + 1]) < key(a[i]):  # strict: equal neighbours stay put (stability)
                a[i], a[i + 1] = a[i + 1], a[i]
                swapped = True
        if not swapped:
            break
    return a


def selection_sort(items: Sequence, key: Callable = _identity) -> list:
    """Pick the minimum of the unsorted suffix and swap it to the front. NOT stable.

    The long-distance swap can jump an element over an equal one, which is why
    selection sort is not stable. Exactly n-1 swaps at most: useful when writes are costly.
    Complexity: O(n^2) time in every case, O(1) extra space.
    """
    a = list(items)
    for i in range(len(a)):
        smallest = i
        for j in range(i + 1, len(a)):
            if key(a[j]) < key(a[smallest]):
                smallest = j
        a[i], a[smallest] = a[smallest], a[i]
    return a


def insertion_sort(items: Sequence, key: Callable = _identity) -> list:
    """Grow a sorted prefix by inserting the next element into place. STABLE.

    Elements are shifted right only while they are strictly greater than the one
    being inserted, so equal keys keep their order.
    Complexity: O(n^2) worst, O(n) on nearly sorted input, O(1) extra space.
    """
    a = list(items)
    for i in range(1, len(a)):
        x = a[i]
        j = i - 1
        while j >= 0 and key(x) < key(a[j]):
            a[j + 1] = a[j]
            j -= 1
        a[j + 1] = x
    return a


def _merge(left: list, right: list, key: Callable) -> list:
    """Merge two sorted lists; on equal keys the LEFT element goes first (stability)."""
    out, i, j = [], 0, 0
    while i < len(left) and j < len(right):
        if key(right[j]) < key(left[i]):
            out.append(right[j])
            j += 1
        else:
            out.append(left[i])
            i += 1
    out.extend(left[i:])
    out.extend(right[j:])
    return out


def merge_sort(items: Sequence, key: Callable = _identity) -> list:
    """Top-down merge sort: split in half (left half gets ``n // 2``), sort, merge. STABLE.

    Complexity: O(n log n) time in every case, O(n) extra space.
    """
    a = list(items)
    if len(a) <= 1:
        return a
    mid = len(a) // 2
    return _merge(merge_sort(a[:mid], key), merge_sort(a[mid:], key), key)


def quick_sort(items: Sequence, key: Callable = _identity) -> list:
    """Quick sort with a median-of-three pivot and a three-way (Dutch flag) partition. NOT stable.

    Three-way partitioning keeps "all equal" inputs at O(n log n)-ish instead of
    O(n^2); median-of-three avoids the O(n^2) trap on already sorted input.
    Recursing into the smaller side first bounds the stack depth at O(log n).
    Complexity: O(n log n) expected, O(n^2) worst, O(log n) stack.
    """
    a = list(items)

    def sort_range(lo: int, hi: int) -> None:  # sorts a[lo..hi] inclusive
        while lo < hi:
            mid = (lo + hi) // 2
            trio = sorted([a[lo], a[mid], a[hi]], key=key)
            pivot = key(trio[1])
            lt, i, gt = lo, lo, hi  # a[lo:lt] < pivot, a[lt:i] == pivot, a[gt+1:hi+1] > pivot
            while i <= gt:
                k = key(a[i])
                if k < pivot:
                    a[lt], a[i] = a[i], a[lt]
                    lt += 1
                    i += 1
                elif pivot < k:
                    a[i], a[gt] = a[gt], a[i]
                    gt -= 1
                else:
                    i += 1
            if lt - lo < hi - gt:
                sort_range(lo, lt - 1)
                lo = gt + 1
            else:
                sort_range(gt + 1, hi)
                hi = lt - 1

    sort_range(0, len(a) - 1)
    return a


def heap_sort(items: Sequence, key: Callable = _identity) -> list:
    """Build a max-heap in place (bottom-up), then repeatedly swap the root to the end. NOT stable.

    Complexity: O(n log n) time in every case, O(1) extra space.
    """
    a = list(items)

    def sift_down(root: int, size: int) -> None:
        while True:
            largest, left, right = root, 2 * root + 1, 2 * root + 2
            if left < size and key(a[largest]) < key(a[left]):
                largest = left
            if right < size and key(a[largest]) < key(a[right]):
                largest = right
            if largest == root:
                return
            a[root], a[largest] = a[largest], a[root]
            root = largest

    for root in range(len(a) // 2 - 1, -1, -1):
        sift_down(root, len(a))
    for end in range(len(a) - 1, 0, -1):
        a[0], a[end] = a[end], a[0]
        sift_down(0, end)
    return a


def counting_sort(items: Sequence, key: Callable = _identity) -> list:
    """Counting sort on integer keys, offset by the minimum so negatives work. STABLE.

    Counts -> prefix sums (each key's end position) -> place elements walking the
    input from RIGHT to LEFT. Walking right-to-left while decrementing the end
    positions is what keeps equal keys in input order.
    Complexity: O(n + k) time and space, ``k = max - min + 1``. Only for small ranges.
    """
    a = list(items)
    if not a:
        return a
    low = min(key(x) for x in a)
    high = max(key(x) for x in a)
    counts = [0] * (high - low + 1)
    for x in a:
        counts[key(x) - low] += 1
    for i in range(1, len(counts)):
        counts[i] += counts[i - 1]  # counts[i] = one past the last slot for key low + i
    out = [None] * len(a)
    for x in reversed(a):
        counts[key(x) - low] -= 1
        out[counts[key(x) - low]] = x
    return out


def radix_sort(items: Sequence, key: Callable = _identity) -> list:
    """LSD radix sort, base 10, on integer keys. STABLE.

    Negatives: every key is shifted by the minimum (``key - min >= 0``), digits are
    taken from the shifted value, and the shift is undone implicitly because we
    move whole elements, not keys. Shifting keeps one uniform pass loop and keeps
    the sort stable (splitting into negatives/non-negatives and reversing the
    negative part would break stability). Use 64-bit arithmetic: with keys in
    [-10^9, 10^9] the shifted key reaches 2*10^9.

    Each pass is a stable counting sort on one digit; stability of every pass is
    exactly why LSD radix sort is correct.
    Complexity: O(d * (n + 10)) time, ``d`` = digits of ``max - min``; O(n) extra space.
    """
    a = list(items)
    if not a:
        return a
    low = min(key(x) for x in a)
    span = max(key(x) for x in a) - low
    place = 1
    while True:
        buckets: list[list] = [[] for _ in range(10)]
        for x in a:
            buckets[(key(x) - low) // place % 10].append(x)
        a = [x for bucket in buckets for x in bucket]
        place *= 10
        if place > span:  # every digit of the largest shifted key has been used
            break
    return a


def bucket_sort(items: Sequence, key: Callable = _identity) -> list:
    """Bucket sort for integer keys: ``n`` buckets over ``[min, max]``, insertion sort inside. STABLE.

    Bucket of ``x`` = ``(key(x) - min) * n // (max - min + 1)``, always in ``[0, n-1]``
    (dividing by ``max - min`` instead would put the maximum in bucket ``n``). The
    product can exceed 32 bits, so use 64-bit integers. Elements are distributed
    in input order and each bucket is insertion-sorted, so the result is stable.
    Complexity: O(n) expected for uniform keys, O(n^2) worst (all in one bucket), O(n) space.
    """
    a = list(items)
    n = len(a)
    if n == 0:
        return a
    low = min(key(x) for x in a)
    width = max(key(x) for x in a) - low + 1
    buckets: list[list] = [[] for _ in range(n)]
    for x in a:
        buckets[(key(x) - low) * n // width].append(x)
    return [x for bucket in buckets for x in insertion_sort(bucket, key)]


def shell_sort(items: Sequence, key: Callable = _identity) -> list:
    """Gapped insertion sort with Shell's original gaps n/2, n/4, ..., 1. NOT stable.

    Large gaps move far-away elements quickly; the final gap of 1 is a plain
    insertion sort on an almost sorted list, which is what guarantees correctness.
    Complexity: O(n^2) worst with these gaps (better gap sequences exist), O(1) space.
    """
    a = list(items)
    gap = len(a) // 2
    while gap > 0:
        for i in range(gap, len(a)):
            x = a[i]
            j = i
            while j >= gap and key(x) < key(a[j - gap]):
                a[j] = a[j - gap]
                j -= gap
            a[j] = x
        gap //= 2
    return a


MIN_RUN = 32


def tim_sort(items: Sequence, key: Callable = _identity) -> list:
    """Simplified Timsort: natural runs, extended to MIN_RUN by binary insertion, merged. STABLE.

    1. Scan left to right for a natural run: non-descending (``a[i] <= a[i+1]``), or
       STRICTLY descending (``a[i] > a[i+1]``), which is reversed in place. Only
       strictly descending runs may be reversed: reversing ``5a 5b`` would swap
       equal keys and break stability.
    2. A run shorter than ``MIN_RUN`` (fixed at 32 here; CPython computes 32..64 from n)
       is extended to ``min(MIN_RUN, remaining)`` elements with binary insertion
       sort. The insertion point is AFTER any equal keys (upper bound), for stability.
    3. Runs are pushed on a stack and merged (left run wins ties) while the
       stack invariants hold: for the top three run lengths X (top), Y, Z we
       require Z > Y + X and Y > X; also W > Z + Y one level deeper (the fix for
       the 2015 invariant bug). At the end the stack is collapsed.
    No galloping mode: it is a speed optimisation and does not change the output.
    Complexity: O(n log n) worst, O(n) on already sorted input, O(n) extra space.
    """
    a = list(items)
    n = len(a)
    runs: list[list[int]] = []  # stack of [start, length]

    def binary_insertion(lo: int, hi: int, start: int) -> None:
        """a[lo:start] is sorted; insert a[start..hi-1] one by one."""
        for i in range(start, hi):
            x = a[i]
            left, right = lo, i
            while left < right:  # upper bound: first position whose key is > key(x)
                mid = (left + right) // 2
                if key(x) < key(a[mid]):
                    right = mid
                else:
                    left = mid + 1
            a[left + 1:i + 1] = a[left:i]
            a[left] = x

    def merge_at(i: int) -> None:
        start1, len1 = runs[i]
        start2, len2 = runs[i + 1]
        a[start1:start2 + len2] = _merge(a[start1:start2], a[start2:start2 + len2], key)
        runs[i] = [start1, len1 + len2]
        del runs[i + 1]

    def merge_collapse() -> None:
        while len(runs) > 1:
            k = len(runs) - 2
            if (k > 0 and runs[k - 1][1] <= runs[k][1] + runs[k + 1][1]) or \
                    (k > 1 and runs[k - 2][1] <= runs[k - 1][1] + runs[k][1]):
                if runs[k - 1][1] < runs[k + 1][1]:
                    k -= 1
                merge_at(k)
            elif runs[k][1] <= runs[k + 1][1]:
                merge_at(k)
            else:
                break

    lo = 0
    while lo < n:
        hi = lo + 1  # natural run is a[lo:hi]
        if hi < n:
            if key(a[hi]) < key(a[lo]):
                while hi + 1 < n and key(a[hi + 1]) < key(a[hi]):
                    hi += 1
                a[lo:hi + 1] = a[lo:hi + 1][::-1]
            else:
                while hi + 1 < n and not key(a[hi + 1]) < key(a[hi]):
                    hi += 1
            hi += 1
        forced = min(lo + MIN_RUN, n)
        if hi < forced:
            binary_insertion(lo, forced, hi)
            hi = forced
        runs.append([lo, hi - lo])
        merge_collapse()
        lo = hi
    while len(runs) > 1:  # force collapse
        k = len(runs) - 2
        if k > 0 and runs[k - 1][1] < runs[k + 1][1]:
            k -= 1
        merge_at(k)
    return a


SORTS = {
    "bubble_sort": bubble_sort, "selection_sort": selection_sort, "insertion_sort": insertion_sort,
    "merge_sort": merge_sort, "quick_sort": quick_sort, "heap_sort": heap_sort,
    "counting_sort": counting_sort, "radix_sort": radix_sort, "bucket_sort": bucket_sort,
    "shell_sort": shell_sort, "tim_sort": tim_sort,
}
STABLE_SORTS = ["bubble_sort", "insertion_sort", "merge_sort", "counting_sort", "radix_sort", "tim_sort"]


def sorting_extension() -> dict:
    extra = {
        "two elements reversed": [2, 1],
        "two equal": [5, 5],
        "radix multi-digit": [170, 45, 75, 90, 802, 24, 2, 66],
        "radix with negatives": [170, -45, 75, -90, -802, 24, -2, 66, 0],
        "only negatives": [-3, -1, -2, -10, -7],
        "bucket: maximum appears twice": [10, 0, 10, 5],
        "zeros and ones": [1, 0, 1, 0, 0, 1],
        "timsort: ascending, descending and noise (100)":
            list(range(40)) + list(range(59, 19, -1)) + _lcg(7, 20, -50, 50),
        "timsort: reverse sorted with duplicates (70)": [i // 2 for i in range(69, -1, -1)],
        "timsort: organ pipe (64)": list(range(32)) + list(range(31, -1, -1)),
        "sorted (70)": list(range(-35, 35)),
        "pseudo random (150)": _lcg(42, 150, -5000, 5000),
        "many duplicates (80)": _lcg(3, 80, 0, 4),
    }
    wide = {
        "extremes": [1000000000, -1000000000, 0, 999999999, -999999999, 123456789],
        "single extreme": [-1000000000],
        "pseudo random wide (40)": _lcg(11, 40, -1000000000, 1000000000),
    }
    records_100 = [[k, f"t{99 - i:02d}"] for i, k in enumerate(_lcg(5, 100, -4, 5))]
    stability = {
        "empty": [],
        "equal keys keep input order": [[1, "d"], [1, "c"], [1, "b"], [1, "a"]],
        "mixed keys": [[3, "a"], [1, "b"], [3, "c"], [2, "d"], [1, "e"], [2, "f"]],
        "negative keys": [[-5, "g"], [10, "f"], [-5, "e"], [0, "d"], [10, "c"], [-100, "b"], [0, "a"]],
        "descending pairs with ties": [[5, "a"], [5, "b"], [4, "c"], [4, "d"], [3, "e"], [3, "f"], [2, "g"]],
        "multi-digit keys": [[170, "f"], [45, "e"], [170, "d"], [802, "c"], [45, "b"], [2, "a"]],
        "100 records, 10 distinct keys": records_100,
    }

    def check(values):
        expected = sorted(values)
        for name, fn in SORTS.items():
            assert fn(values) == expected, (name, values)
        return expected

    first = lambda r: r[0]  # noqa: E731

    def check_stable(records):
        expected = sorted(records, key=first)  # Python's sort is stable
        for name in STABLE_SORTS:
            assert SORTS[name](records, first) == expected, (name, records)
        for name in ("bucket_sort", "shell_sort", "quick_sort", "heap_sort", "selection_sort"):
            got = SORTS[name](records, first)
            assert [r[0] for r in got] == [r[0] for r in expected], name
        return expected

    wide_sorts = [s for s in SORTS if s != "counting_sort"]
    out = {
        "algorithms": list(SORTS),
        "extra_cases": [{"name": n, "input": v, "expected": check(v)} for n, v in extra.items()],
        "wide_range_cases": [{"name": n, "input": v, "expected": sorted(v)} for n, v in wide.items()],
        "wide_range_algorithms": wide_sorts,
        "stable_algorithms": STABLE_SORTS,
        "stability_cases": [{"name": n, "records": r, "expected": check_stable(r)} for n, r in stability.items()],
    }
    for case in out["wide_range_cases"]:
        for name in wide_sorts:
            assert SORTS[name](case["input"]) == case["expected"], name
    return out


# ==========================================================================
# Searching
# ==========================================================================
# All "sorted" searches return the LEFTMOST index of target, or -1 (same
# contract as binary_search). Arrays are sorted ascending and may hold duplicates.

def linear_search(items: Sequence[int], target: int) -> int:
    """First index of ``target`` in an unsorted list, or -1. O(n) time, O(1) space."""
    for i, x in enumerate(items):
        if x == target:
            return i
    return -1


def lower_bound(items: Sequence[int], target: int) -> int:
    """First index ``i`` with ``items[i] >= target`` (``len(items)`` if none). O(log n)."""
    lo, hi = 0, len(items)
    while lo < hi:
        mid = (lo + hi) // 2
        if items[mid] < target:
            lo = mid + 1
        else:
            hi = mid
    return lo


def binary_search(items: Sequence[int], target: int) -> int:
    """Leftmost index of ``target`` or -1, built on lower_bound. O(log n)."""
    i = lower_bound(items, target)
    return i if i < len(items) and items[i] == target else -1


def search_rotated(items: Sequence[int], target: int) -> int:
    """Index of ``target`` in a rotated sorted list of DISTINCT values, or -1. O(log n).

    At every step one half of ``[lo, hi]`` is sorted; keep the half that can hold target.
    """
    lo, hi = 0, len(items) - 1
    while lo <= hi:
        mid = (lo + hi) // 2
        if items[mid] == target:
            return mid
        if items[lo] <= items[mid]:  # left half sorted
            if items[lo] <= target < items[mid]:
                hi = mid - 1
            else:
                lo = mid + 1
        else:  # right half sorted
            if items[mid] < target <= items[hi]:
                lo = mid + 1
            else:
                hi = mid - 1
    return -1


def isqrt_floor(n: int) -> int:
    """floor(sqrt(n)) for n >= 0 by binary search (helper for jump search)."""
    lo, hi = 0, n + 1
    while hi - lo > 1:
        mid = (lo + hi) // 2
        if mid <= n // mid:  # mid * mid <= n without overflow
            lo = mid
        else:
            hi = mid
    return lo


def jump_search(items: Sequence[int], target: int) -> int:
    """Jump ahead in blocks of ``floor(sqrt(n))``, then scan one block linearly. Leftmost or -1.

    We jump while the LAST element of the current block is < target, so the first
    block whose last element is >= target is the only block that can hold the
    leftmost copy (every earlier block ends below target).
    Complexity: O(sqrt n) time, O(1) space.
    """
    n = len(items)
    if n == 0:
        return -1
    step = isqrt_floor(n)  # >= 1 because n >= 1
    prev, end = 0, step
    while end < n and items[end - 1] < target:
        prev, end = end, end + step
    for i in range(prev, min(end, n)):
        if items[i] == target:
            return i
        if items[i] > target:
            return -1
    return -1


def interpolation_search(items: Sequence[int], target: int) -> int:
    """Guess the position from the values, like looking up a name in a phone book. Leftmost or -1.

    probe = lo + (target - a[lo]) * (hi - lo) // (a[hi] - a[lo])

    The numerator is >= 0 and the denominator > 0 inside the loop, so floor and
    truncating division agree in every language. If ``a[lo] == a[hi]`` the whole
    range is one value (== target, because a[lo] <= target <= a[hi]): probe ``lo``
    instead of dividing by zero. After a hit we step LEFT over equal values to
    return the leftmost copy (equal values are contiguous).
    Use 64-bit arithmetic for the product.
    Complexity: O(log log n) expected on uniform data, O(n) worst; O(1) space.
    """
    lo, hi = 0, len(items) - 1
    while lo <= hi and items[lo] <= target <= items[hi]:
        if items[hi] == items[lo]:
            pos = lo
        else:
            pos = lo + (target - items[lo]) * (hi - lo) // (items[hi] - items[lo])
        if items[pos] == target:
            while pos > 0 and items[pos - 1] == target:
                pos -= 1
            return pos
        if items[pos] < target:
            lo = pos + 1
        else:
            hi = pos - 1
    return -1


def exponential_search(items: Sequence[int], target: int) -> int:
    """Double ``bound`` (1, 2, 4, ...) while ``a[bound] < target``, then lower_bound inside. Leftmost or -1.

    When the loop stops, every index < bound // 2 holds a value < target (they were
    passed over), so a lower bound over ``[bound // 2, min(bound, n - 1)]`` finds
    the leftmost copy. Good for unbounded/very long lists when target is near the front.
    Complexity: O(log i) time where i is the answer's position, O(1) space.
    """
    n = len(items)
    if n == 0:
        return -1
    bound = 1
    while bound < n and items[bound] < target:
        bound *= 2
    lo, hi = bound // 2, min(bound, n - 1) + 1  # search [lo, hi)
    while lo < hi:
        mid = (lo + hi) // 2
        if items[mid] < target:
            lo = mid + 1
        else:
            hi = mid
    return lo if lo < n and items[lo] == target else -1


def ternary_search(items: Sequence[int]) -> int:
    """Index of the maximum of a STRICTLY unimodal list (strictly up, then strictly down).

    Either side may be empty (a strictly increasing or decreasing list is unimodal).
    While the range has more than 3 elements, compare the two third-points
    ``m1 = lo + (hi - lo) // 3`` and ``m2 = hi - (hi - lo) // 3``:
    ``a[m1] < a[m2]`` -> the peak is right of m1 (``lo = m1 + 1``); otherwise the
    peak is left of m2 (``hi = m2 - 1``; on ``a[m1] == a[m2]`` the peak is strictly
    between them, so this is still safe). Then scan the last <= 3 elements and
    return the first index of the largest.

    Plateaus break the precondition: when equal neighbours sit away from the peak
    the comparison cannot tell which side the peak is on and the function may
    return a non-maximum (the algorithm is still deterministic). Fixtures contain
    no plateaus. Raises ``ValueError`` on an empty list.
    Complexity: O(log n) comparisons, O(1) space.
    """
    if not items:
        raise ValueError("ternary search of an empty list")
    lo, hi = 0, len(items) - 1
    while hi - lo > 2:
        m1 = lo + (hi - lo) // 3
        m2 = hi - (hi - lo) // 3
        if items[m1] < items[m2]:
            lo = m1 + 1
        else:
            hi = m2 - 1
    best = lo
    for i in range(lo + 1, hi + 1):
        if items[i] > items[best]:
            best = i
    return best


def integer_sqrt(n: int) -> int:
    """floor(sqrt(n)) by binary search on the answer; ValueError if n < 0.

    The predicate ``x * x <= n`` is monotone (true, ..., true, false, ...), so we
    binary-search the last x where it holds. Compare ``mid <= n // mid`` (or use a
    capped upper bound): ``mid * mid`` overflows 64 bits for n near 2^53.
    Complexity: O(log n).
    """
    if n < 0:
        raise ValueError("integer_sqrt of a negative number")
    return isqrt_floor(n)


def ship_within_days(weights: Sequence[int], days: int) -> int:
    """Smallest ship capacity that ships all packages, IN ORDER, within ``days`` days.

    Each day loads a contiguous run of packages whose total is <= capacity.
    Feasibility is monotone in capacity, and the answer lies in
    ``[max(weights), sum(weights)]``: binary-search the first feasible capacity.
    Raises ``ValueError`` if weights is empty, any weight <= 0 or days < 1.
    Complexity: O(n log(sum)) time, O(1) space.
    """
    if not weights or days < 1 or any(w <= 0 for w in weights):
        raise ValueError("need a non-empty list of positive weights and days >= 1")

    def days_needed(capacity: int) -> int:
        used, load = 1, 0
        for w in weights:
            if load + w > capacity:
                used, load = used + 1, 0
            load += w
        return used

    lo, hi = max(weights), sum(weights)
    while lo < hi:
        mid = (lo + hi) // 2
        if days_needed(mid) <= days:
            hi = mid
        else:
            lo = mid + 1
    return lo


def min_eating_speed(piles: Sequence[int], h: int) -> int:
    """Koko eating bananas: smallest integer speed k >= 1 with sum(ceil(p / k)) <= h.

    Hours needed fall as k grows (monotone), the answer is in ``[1, max(piles)]``.
    ``ceil(p / k)`` is computed as ``(p + k - 1) // k`` to stay in integers.
    Raises ``ValueError`` if piles is empty, any pile <= 0, or h < len(piles)
    (each pile needs at least one hour, so no speed can work).
    Complexity: O(n log(max pile)) time, O(1) space.
    """
    if not piles or any(p <= 0 for p in piles) or h < len(piles):
        raise ValueError("need non-empty positive piles and h >= len(piles)")
    lo, hi = 1, max(piles)
    while lo < hi:
        mid = (lo + hi) // 2
        if sum((p + mid - 1) // mid for p in piles) <= h:
            hi = mid
        else:
            lo = mid + 1
    return lo


def searching_extension() -> dict:
    linear = [("empty", [], 1), ("first of duplicates", [4, 2, 7, 2], 2), ("missing", [4, 2, 7], 9),
              ("single hit", [5], 5), ("negatives", [-1, -3, -1], -1), ("last element", [3, 1, 2], 2)]
    powers = [2 ** i for i in range(21)]
    threes = list(range(0, 300, 3))
    sorted_cases = [
        ("empty", [], 5), ("single hit", [4], 4), ("single miss", [4], 5),
        ("first", [1, 3, 5, 7, 9], 1), ("last", [1, 3, 5, 7, 9], 9), ("missing middle", [1, 3, 5, 7, 9], 4),
        ("below range", [1, 3, 5], -10), ("above range", [1, 3, 5], 10),
        ("leftmost at start", [2, 2, 2, 3], 2), ("all equal hit", [7, 7, 7, 7, 7], 7),
        ("all equal miss above", [7, 7, 7, 7, 7], 8), ("all equal miss below", [7, 7, 7, 7, 7], 6),
        ("non-uniform powers of two hit", powers, 1024), ("non-uniform powers of two miss", powers, 3),
        ("multiples of three hit", threes, 150), ("multiples of three miss", threes, 151),
        ("multiples of three last", threes, 297), ("multiples of three first", threes, 0),
        ("long block of duplicates", [1] + [5] * 30 + [9], 5),
        ("negatives and a huge gap", [-1000, -500, -10, 0, 0, 3, 1000000], 0),
        ("negative target", [-1000, -500, -10, 0, 0, 3, 1000000], -10),
        ("target at index 16 of 17", list(range(17)), 16),
        ("duplicates straddle a jump block", [0, 1, 2, 3, 3, 3, 3, 3, 3, 4, 5, 6, 7, 8, 9, 10], 3),
    ]
    rotated = [("rotated hit", [4, 5, 6, 7, 0, 1, 2], 0), ("rotated miss", [4, 5, 6, 7, 0, 1, 2], 3),
               ("single miss", [1], 0), ("single hit", [1], 1), ("empty", [], 5), ("two elements", [3, 1], 1),
               ("not rotated", [1, 2, 3, 4, 5], 4), ("pivot at front", [5, 1, 2, 3, 4], 5),
               ("pivot at end", [2, 3, 4, 5, 1], 1), ("negatives", [-2, 0, 7, -9, -5], -9)]
    unimodal = [("rise then fall", [1, 3, 5, 7, 6, 2]), ("single", [9]), ("two rising", [1, 2]),
                ("two falling", [2, 1]), ("strictly increasing", list(range(1, 11))),
                ("strictly decreasing", list(range(10, 0, -1))), ("empty", []),
                ("negatives", [-5, -3, -1, -2]), ("three elements peak middle", [1, 3, 2]),
                ("long, peak late", list(range(0, 74, 2)) + list(range(71, 45, -2))),
                ("long, peak at index 1", [0, 100] + list(range(99, 71, -1)))]
    sqrts = [0, 1, 2, 3, 4, 15, 16, 17, 99, 100, 2147395599, 2147483647, 999999999999, 1000000000000,
             9007199254740991, -1]
    ships = [("ten packages five days", list(range(1, 11)), 5), ("leetcode example 2", [3, 2, 2, 4, 1, 4], 3),
             ("leetcode example 3", [1, 2, 3, 1, 1], 4), ("single package", [10], 1),
             ("one per day", [5, 5, 5], 3), ("all in one day", [5, 5, 5], 1),
             ("more days than packages", [1, 2, 3], 10), ("empty weights", [], 1),
             ("zero days", [1, 2], 0), ("non-positive weight", [0, 1], 1)]
    kokos = [("leetcode example 1", [3, 6, 7, 11], 8), ("one hour per pile", [30, 11, 23, 4, 20], 5),
             ("one spare hour", [30, 11, 23, 4, 20], 6), ("single pile", [1], 1),
             ("huge pile", [1000000000], 2), ("plenty of time", [5, 5], 10), ("impossible", [3, 3], 1),
             ("empty piles", [], 3), ("non-positive pile", [0], 1)]

    for _, a, t in sorted_cases:
        want = binary_search(a, t)
        for fn in (jump_search, interpolation_search, exponential_search):
            assert fn(a, t) == want, (fn.__name__, a, t)
    for _, a in unimodal:
        if a:
            assert a[ternary_search(a)] == max(a)

    return {
        "linear_search": [{"name": n, "array": a, "target": t, "expected": linear_search(a, t)}
                          for n, a, t in linear],
        "sorted_search_algorithms": ["binary_search", "jump_search", "interpolation_search",
                                     "exponential_search"],
        "sorted_search": [{"name": n, "array": a, "target": t, "expected": binary_search(a, t),
                           "lower_bound": lower_bound(a, t)} for n, a, t in sorted_cases],
        "search_rotated": [{"name": n, "array": a, "target": t, "expected": search_rotated(a, t)}
                           for n, a, t in rotated],
        "ternary_search": [{"name": n, "array": a, "expected": _attempt(ternary_search, a)} for n, a in unimodal],
        "integer_sqrt": [{"n": n, "expected": _attempt(integer_sqrt, n)} for n in sqrts],
        "ship_within_days": [{"name": n, "weights": w, "days": d, "expected": _attempt(ship_within_days, w, d)}
                             for n, w, d in ships],
        "min_eating_speed": [{"name": n, "piles": p, "h": h, "expected": _attempt(min_eating_speed, p, h)}
                             for n, p, h in kokos],
    }


# ==========================================================================
# Graph support (graphutil)
# ==========================================================================
# Plain inputs everywhere: n vertices 0..n-1 and edges [u, v] or [u, v, w]
# (w defaults to 1). Adjacency lists keep EDGE INSERTION ORDER; an undirected
# edge is appended to adj[u] and then adj[v] at insertion time, so an
# undirected self-loop [u, u] appears twice in adj[u]. Parallel edges are kept.

def validate(n: int, edges: Sequence[Sequence[int]], source: int | None = None) -> None:
    """Raise ValueError for n < 0, an endpoint outside [0, n) or a source outside [0, n)."""
    if n < 0:
        raise ValueError("vertex count must be non-negative")
    for e in edges:
        if not (0 <= e[0] < n and 0 <= e[1] < n):
            raise ValueError(f"edge {e} has an endpoint outside [0, {n})")
    if source is not None and not 0 <= source < n:
        raise ValueError(f"source {source} outside [0, {n})")


def adjacency(n: int, edges: Sequence[Sequence[int]], directed: bool) -> list[list[tuple[int, int]]]:
    """Build insertion-ordered adjacency lists of ``(neighbour, weight)`` pairs. O(V + E)."""
    validate(n, edges)
    adj: list[list[tuple[int, int]]] = [[] for _ in range(n)]
    for e in edges:
        u, v = e[0], e[1]
        w = e[2] if len(e) > 2 else 1
        adj[u].append((v, w))
        if not directed:
            adj[v].append((u, w))
    return adj


def normalise_groups(groups: list[list[int]]) -> list[list[int]]:
    """Sort each group ascending, then sort the groups by their first (smallest) element."""
    return sorted((sorted(g) for g in groups), key=lambda g: g[0])


# ==========================================================================
# Graph traversal
# ==========================================================================

def bfs(n: int, edges, directed: bool, source: int) -> list[int]:
    """Vertices in the order BFS reaches them from ``source``; mark seen on ENQUEUE. O(V + E)."""
    validate(n, edges, source)
    adj = adjacency(n, edges, directed)
    seen, order, queue = {source}, [], deque([source])
    while queue:
        u = queue.popleft()
        order.append(u)
        for v, _ in adj[u]:
            if v not in seen:
                seen.add(v)
                queue.append(v)
    return order


def dfs(n: int, edges, directed: bool, source: int) -> list[int]:
    """Pre-order of a RECURSIVE DFS from ``source``, neighbours in adjacency order. O(V + E).

    An iterative version must reproduce this order exactly (push neighbours in
    reverse, or keep an index per vertex).
    """
    validate(n, edges, source)
    adj = adjacency(n, edges, directed)
    seen, order = [False] * n, []

    def visit(u: int) -> None:
        seen[u] = True
        order.append(u)
        for v, _ in adj[u]:
            if not seen[v]:
                visit(v)

    visit(source)
    return order


def has_cycle(n: int, edges, directed: bool) -> bool:
    """True if the graph has a cycle. Multigraph semantics.

    Directed: DFS with three colours (white/grey/black); an edge to a GREY vertex
    (still on the recursion stack) closes a cycle. A self-loop is a cycle. An edge
    to a BLACK vertex is not (diamond 0->1->3, 0->2->3 is acyclic).

    Undirected: a self-loop is a cycle and two parallel edges u-v are a cycle.
    DFS skips only the EDGE it arrived by (by edge index), not every edge back to
    the parent vertex; skipping the parent vertex would miss parallel-edge cycles.
    Complexity: O(V + E) time and space.
    """
    validate(n, edges)
    if directed:
        adj = adjacency(n, edges, True)
        colour = [0] * n  # 0 white, 1 grey (on stack), 2 black (finished)

        def visit(u: int) -> bool:
            colour[u] = 1
            for v, _ in adj[u]:
                if colour[v] == 1 or (colour[v] == 0 and visit(v)):
                    return True
            colour[u] = 2
            return False

        return any(colour[s] == 0 and visit(s) for s in range(n))

    inc: list[list[tuple[int, int]]] = [[] for _ in range(n)]  # (neighbour, edge index)
    for idx, e in enumerate(edges):
        inc[e[0]].append((e[1], idx))
        inc[e[1]].append((e[0], idx))
    seen = [False] * n

    def visit_undirected(u: int, via_edge: int) -> bool:
        seen[u] = True
        for v, idx in inc[u]:
            if idx == via_edge:
                continue
            if seen[v] or visit_undirected(v, idx):
                return True
        return False

    return any(not seen[s] and visit_undirected(s, -1) for s in range(n))


def connected_components(n: int, edges) -> list[list[int]]:
    """Connected components of an UNDIRECTED graph (edges are treated as undirected).

    Normalised: each component sorted ascending, components sorted by smallest
    vertex. Isolated vertices are singleton components; n = 0 gives [].
    Complexity: O(V + E) (BFS from each unvisited vertex in ascending order).
    """
    adj = adjacency(n, edges, False)
    seen, groups = [False] * n, []
    for s in range(n):
        if seen[s]:
            continue
        seen[s], group, queue = True, [], deque([s])
        while queue:
            u = queue.popleft()
            group.append(u)
            for v, _ in adj[u]:
                if not seen[v]:
                    seen[v] = True
                    queue.append(v)
        groups.append(group)
    return normalise_groups(groups)


def bipartite_coloring(n: int, edges) -> list[int]:
    """Canonical 2-colouring of an undirected graph, or [] if it is not bipartite.

    Each component's smallest vertex gets colour 0. A connected bipartite graph has
    exactly two 2-colourings (swap the colours), so pinning the smallest vertex
    makes the answer unique whatever traversal is used. A self-loop makes the
    graph non-bipartite. n = 0 also returns [] (and is bipartite).
    Complexity: O(V + E).
    """
    adj = adjacency(n, edges, False)
    colour = [-1] * n
    for s in range(n):
        if colour[s] != -1:
            continue
        colour[s] = 0
        queue = deque([s])
        while queue:
            u = queue.popleft()
            for v, _ in adj[u]:
                if colour[v] == -1:
                    colour[v] = 1 - colour[u]
                    queue.append(v)
                elif colour[v] == colour[u]:
                    return []
    return colour


def is_bipartite(n: int, edges) -> bool:
    """True if the undirected graph can be 2-coloured (no odd cycle, no self-loop)."""
    return n == 0 or bipartite_coloring(n, edges) != []


def graphtraversal_file(existing_graph: dict) -> dict:
    traversal = copy.deepcopy(existing_graph["traversal"])
    for case in traversal:  # the copied cases must agree with this module's reference
        assert bfs(case["n"], case["edges"], case["directed"], case["source"]) == case["bfs"]
        assert dfs(case["n"], case["edges"], case["directed"], case["source"]) == case["dfs"]
    new_traversal = [
        ("self-loop and parallel edges", 3, False, [[0, 0], [0, 1], [0, 1], [1, 2]], 0),
        ("directed: edge order decides", 5, True, [[0, 3], [0, 1], [1, 4], [3, 4], [4, 2]], 0),
        ("single vertex", 1, False, [], 0),
        ("dfs goes deep before wide", 7, False, [[0, 1], [0, 2], [1, 3], [3, 2], [2, 4], [4, 5], [5, 6]], 0),
        ("weights are ignored", 4, True, [[0, 1, 5], [0, 2, 1], [2, 3, 2], [1, 3, 9]], 0),
        ("directed: cannot walk an edge backwards", 3, True, [[1, 0], [1, 2]], 0),
        ("source out of range", 3, False, [[0, 1]], 3),
        ("edge endpoint out of range", 2, False, [[0, 2]], 0),
    ]
    traversal += [{"name": nm, "n": k, "directed": d, "edges": e, "source": s,
                   "bfs": _attempt(bfs, k, e, d, s), "dfs": _attempt(dfs, k, e, d, s)}
                  for nm, k, d, e, s in new_traversal]

    cycles = [
        ("undirected tree", 5, False, [[0, 1], [0, 2], [1, 3], [1, 4]]),
        ("undirected single edge is not a cycle", 2, False, [[0, 1]]),
        ("undirected triangle", 3, False, [[0, 1], [1, 2], [2, 0]]),
        ("undirected self-loop", 2, False, [[1, 1]]),
        ("undirected parallel edges", 2, False, [[0, 1], [0, 1]]),
        ("undirected cycle in second component", 6, False, [[0, 1], [2, 3], [3, 4], [4, 5], [5, 3]]),
        ("undirected no edges", 3, False, []),
        ("empty graph", 0, False, []),
        ("directed diamond is acyclic", 4, True, [[0, 1], [0, 2], [1, 3], [2, 3]]),
        ("directed triangle", 3, True, [[0, 1], [1, 2], [2, 0]]),
        ("directed self-loop", 2, True, [[0, 1], [1, 1]]),
        ("directed two-cycle", 2, True, [[0, 1], [1, 0]]),
        ("directed cycle not reachable from 0", 4, True, [[0, 1], [2, 3], [3, 2]]),
        ("directed chain", 4, True, [[0, 1], [1, 2], [2, 3]]),
        ("directed cross edge to finished vertex", 4, True, [[0, 1], [2, 1], [2, 3], [3, 0]]),
        ("edge endpoint out of range", 2, True, [[0, 5]]),
    ]
    components = [
        ("empty graph", 0, []), ("single vertex", 1, []),
        ("isolated vertices", 5, [[3, 1]]),
        ("two components, edges out of order", 6, [[5, 3], [4, 0], [0, 2], [1, 5]]),
        ("self-loop only", 3, [[1, 1]]),
        ("one component", 4, [[0, 1], [1, 2], [2, 3], [3, 0]]),
        ("components discovered from high vertex", 7, [[6, 2], [2, 4], [5, 1], [3, 0]]),
        ("edge endpoint out of range", 3, [[0, 3]]),
    ]
    bipartite = [
        ("even cycle", 4, [[0, 1], [1, 2], [2, 3], [3, 0]]),
        ("odd cycle", 3, [[0, 1], [1, 2], [2, 0]]),
        ("self-loop", 2, [[0, 1], [0, 0]]),
        ("isolated vertex and two edges", 5, [[1, 2], [3, 4]]),
        ("tree", 6, [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]]),
        ("empty graph", 0, []),
        ("complete bipartite K2,3", 5, [[0, 2], [0, 3], [0, 4], [1, 2], [1, 3], [1, 4]]),
        ("odd cycle in second component", 6, [[0, 1], [2, 3], [3, 4], [4, 2], [5, 2]]),
        ("parallel edges", 2, [[0, 1], [1, 0]]),
        ("smallest vertex reached last", 4, [[3, 2], [2, 1], [1, 0]]),
        ("edge endpoint out of range", 2, [[0, 2]]),
    ]
    return {
        "traversal": traversal,
        "cycle_detection": [{"name": nm, "n": k, "directed": d, "edges": e,
                             "expected": _attempt(has_cycle, k, e, d)} for nm, k, d, e in cycles],
        "connected_components": [{"name": nm, "n": k, "edges": e, "expected": _attempt(connected_components, k, e)}
                                 for nm, k, e in components],
        "bipartite": [{"name": nm, "n": k, "edges": e, "expected": _attempt(is_bipartite, k, e),
                       "coloring": _attempt(bipartite_coloring, k, e)} for nm, k, e in bipartite],
    }


# ==========================================================================
# Shortest paths
# ==========================================================================

def dijkstra(n: int, edges, directed: bool, source: int) -> list[int]:
    """Single-source distances with non-negative weights; -1 for unreachable vertices.

    Raises ValueError if any edge weight is negative (Dijkstra's greedy "settle the
    closest vertex" step is only correct without negative edges). This reference
    is the simple O(V^2) array version; a binary heap gives O((V + E) log V).
    """
    validate(n, edges, source)
    if any(len(e) > 2 and e[2] < 0 for e in edges):
        raise ValueError("dijkstra needs non-negative weights")
    adj = adjacency(n, edges, directed)
    dist: list[int | None] = [None] * n
    done = [False] * n
    dist[source] = 0
    for _ in range(n):
        u = min((i for i in range(n) if not done[i] and dist[i] is not None), key=lambda i: dist[i], default=None)
        if u is None:
            break
        done[u] = True
        for v, w in adj[u]:
            if dist[v] is None or dist[u] + w < dist[v]:
                dist[v] = dist[u] + w
    return [-1 if d is None else d for d in dist]


def bellman_ford(n: int, edges, directed: bool, source: int) -> list[int | None]:
    """Single-source distances allowing negative weights; ``None`` (JSON null) for unreachable.

    -1 cannot mark "unreachable" here because -1 is a real distance. Relax every
    edge (both directions when undirected) n-1 times, skipping edges whose tail
    is still unreachable; if a further pass can still improve a distance, a
    negative cycle is REACHABLE from the source -> ValueError ("error").
    A negative cycle the source cannot reach does not matter.
    In an undirected graph a negative edge u-v is itself a negative cycle (u->v->u).
    Complexity: O(V * E) time, O(V) space.
    """
    validate(n, edges, source)
    arcs = []
    for e in edges:
        w = e[2] if len(e) > 2 else 1
        arcs.append((e[0], e[1], w))
        if not directed:
            arcs.append((e[1], e[0], w))
    dist: list[int | None] = [None] * n
    dist[source] = 0
    for _ in range(n - 1):
        changed = False
        for u, v, w in arcs:
            if dist[u] is not None and (dist[v] is None or dist[u] + w < dist[v]):
                dist[v] = dist[u] + w
                changed = True
        if not changed:
            break
    for u, v, w in arcs:
        if dist[u] is not None and (dist[v] is None or dist[u] + w < dist[v]):
            raise ValueError("negative cycle reachable from the source")
    return dist


def floyd_warshall(n: int, edges, directed: bool) -> list[list[int | None]]:
    """All-pairs distances; ``None`` (JSON null) where j is unreachable from i.

    dist[i][i] starts at 0; each edge sets dist[u][v] = min(current, w) (parallel
    edges keep the cheapest; a positive self-loop never beats 0). Then the classic
    triple loop with k outermost. If any dist[i][i] < 0 afterwards there is a
    negative cycle somewhere and the whole call fails (ValueError -> "error"),
    even if the cycle is unreachable from some vertices: one bad cycle makes the
    matrix meaningless for the vertices that can reach it, and a single rule is
    easier to test than a partial matrix.
    Complexity: O(V^3) time, O(V^2) space.
    """
    validate(n, edges)
    dist: list[list[int | None]] = [[0 if i == j else None for j in range(n)] for i in range(n)]
    for e in edges:
        w = e[2] if len(e) > 2 else 1
        pairs = [(e[0], e[1])] if directed else [(e[0], e[1]), (e[1], e[0])]
        for u, v in pairs:
            if dist[u][v] is None or w < dist[u][v]:
                dist[u][v] = w
    for k in range(n):
        for i in range(n):
            if dist[i][k] is None:
                continue
            for j in range(n):
                if dist[k][j] is None:
                    continue
                through = dist[i][k] + dist[k][j]
                if dist[i][j] is None or through < dist[i][j]:
                    dist[i][j] = through
    if any(dist[i][i] < 0 for i in range(n)):
        raise ValueError("negative cycle")
    return dist


GRID_MOVES = [(-1, 0), (1, 0), (0, -1), (0, 1)]  # up, down, left, right


def astar_grid(grid: Sequence[str], start: Sequence[int], goal: Sequence[int]) -> int:
    """Length (number of moves) of a shortest 4-neighbour path on a grid, or -1.

    Grid: list of equal-length strings, '.' open, '#' wall. start/goal are
    [row, col]. Moves: up, down, left, right, each costing 1. Heuristic:
    Manhattan distance to goal (admissible and consistent for 4-neighbour unit
    moves, so the first time the goal is popped its g is optimal).
    Errors (ValueError): start or goal outside the grid, an empty grid, rows of
    different length or a character other than '.'/'#'. A start or goal ON a wall
    is not an error: no path exists, return -1. start == goal (open) returns 0.
    Heap order here is (f, h, insertion counter); the output (a length) does not
    depend on tie-breaks.
    Complexity: O(R*C log(R*C)) time, O(R*C) space.
    """
    if not grid or any(len(row) != len(grid[0]) for row in grid) or any(c not in ".#" for row in grid for c in row):
        raise ValueError("grid must be non-empty, rectangular, made of '.' and '#'")
    rows, cols = len(grid), len(grid[0])
    for r, c in (start, goal):
        if not (0 <= r < rows and 0 <= c < cols):
            raise ValueError("start/goal outside the grid")
    (sr, sc), (gr, gc) = start, goal
    if grid[sr][sc] == "#" or grid[gr][gc] == "#":
        return -1

    def h(r: int, c: int) -> int:
        return abs(r - gr) + abs(c - gc)

    best_g = {(sr, sc): 0}
    counter = 0
    heap = [(h(sr, sc), h(sr, sc), counter, 0, sr, sc)]  # (f, h, counter, g, row, col)
    while heap:
        _, _, _, g, r, c = heapq.heappop(heap)
        if g > best_g[(r, c)]:
            continue  # stale entry: a shorter route to (r, c) was pushed later
        if (r, c) == (gr, gc):
            return g
        for dr, dc in GRID_MOVES:
            nr, nc = r + dr, c + dc
            if 0 <= nr < rows and 0 <= nc < cols and grid[nr][nc] == "." and \
                    ((nr, nc) not in best_g or g + 1 < best_g[(nr, nc)]):
                best_g[(nr, nc)] = g + 1
                counter += 1
                heapq.heappush(heap, (g + 1 + h(nr, nc), h(nr, nc), counter, g + 1, nr, nc))
    return -1


def _grid_bfs(grid, start, goal) -> int:
    """Plain BFS on the grid; used only to double-check astar_grid in this module."""
    (sr, sc), (gr, gc) = start, goal
    if grid[sr][sc] == "#" or grid[gr][gc] == "#":
        return -1
    dist = {(sr, sc): 0}
    queue = deque([(sr, sc)])
    while queue:
        r, c = queue.popleft()
        if (r, c) == (gr, gc):
            return dist[(r, c)]
        for dr, dc in GRID_MOVES:
            nr, nc = r + dr, c + dc
            if 0 <= nr < len(grid) and 0 <= nc < len(grid[0]) and grid[nr][nc] == "." and (nr, nc) not in dist:
                dist[(nr, nc)] = dist[(r, c)] + 1
                queue.append((nr, nc))
    return -1


def shortestpath_file(existing_graph: dict) -> dict:
    dij = []
    for case in copy.deepcopy(existing_graph["shortest_path"]):
        assert dijkstra(case["n"], case["edges"], case["directed"], case["source"]) == case["distances"]
        dij.append(case)
    new_dij = [
        ("self-loop and parallel edges", 3, True, [[0, 1, 5], [0, 1, 2], [1, 1, 1], [1, 2, 3]], 0),
        ("single vertex", 1, True, [], 0),
        ("source in the middle, directed", 4, True, [[0, 1, 1], [1, 2, 1], [2, 3, 1], [3, 0, 1]], 2),
        ("greedy first hop is wrong", 4, True, [[0, 1, 1], [1, 3, 10], [0, 2, 4], [2, 3, 1]], 0),
        ("distances above 32 bits", 4, True, [[0, 1, 1000000000], [1, 2, 1000000000], [2, 3, 1000000000]], 0),
        ("missing weight defaults to 1", 3, False, [[0, 1], [1, 2, 5]], 0),
        ("negative weight is an error", 3, True, [[0, 1, 2], [1, 2, -1]], 0),
        ("source out of range", 2, True, [[0, 1, 1]], 2),
    ]
    dij += [{"name": nm, "n": k, "directed": d, "edges": e, "source": s, "distances": _attempt(dijkstra, k, e, d, s)}
            for nm, k, d, e, s in new_dij]

    bf_cases = [
        ("negative edge, no cycle", 4, True, [[0, 1, 4], [0, 2, 5], [1, 2, -3], [2, 3, 2]], 0),
        ("negative distance is a real value", 2, True, [[0, 1, -1]], 0),
        ("negative cycle reachable", 4, True, [[0, 1, 1], [1, 2, -1], [2, 3, -1], [3, 1, -1]], 0),
        ("negative cycle unreachable", 4, True, [[0, 1, 1], [2, 3, -1], [3, 2, -1]], 0),
        ("undirected negative edge is a negative cycle", 3, False, [[0, 1, 2], [1, 2, -1]], 0),
        ("undirected positive weights", 5, False, [[0, 1, 7], [1, 2, 1], [0, 2, 9]], 0),
        ("edges listed backwards need several passes", 5, True, [[3, 4, 1], [2, 3, 1], [1, 2, 1], [0, 1, 1]], 0),
        ("zero-weight cycle is fine", 3, True, [[0, 1, 1], [1, 2, 0], [2, 1, 0]], 0),
        ("single vertex", 1, True, [], 0),
        ("negative self-loop", 2, True, [[0, 1, 3], [1, 1, -1]], 0),
        ("classic weighted", 5, True, [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1], [2, 3, 5], [3, 4, 3]], 0),
        ("source out of range", 2, True, [], 5),
    ]
    for _, k, d, e, s in bf_cases:  # Bellman-Ford must agree with Dijkstra when weights are non-negative
        bf = _attempt(bellman_ford, k, e, d, s)
        if bf != ERROR and all(len(x) < 3 or x[2] >= 0 for x in e):
            assert [(-1 if x is None else x) for x in bf] == dijkstra(k, e, d, s)

    fw_cases = [
        ("classic directed", 4, True, [[0, 1, 5], [0, 3, 10], [1, 2, 3], [2, 3, 1]]),
        ("undirected", 4, False, [[0, 1, 1], [1, 2, 2], [2, 3, 3], [0, 3, 10]]),
        ("unreachable pairs are null", 3, True, [[0, 1, 2]]),
        ("negative edge, no cycle", 3, True, [[0, 1, 4], [1, 2, -2], [0, 2, 3]]),
        ("negative cycle", 3, True, [[0, 1, 1], [1, 2, -1], [2, 0, -1]]),
        ("negative self-loop", 2, True, [[0, 1, 1], [1, 1, -1]]),
        ("positive self-loop ignored", 2, True, [[0, 0, 7], [0, 1, 1]]),
        ("parallel edges keep the minimum", 2, True, [[0, 1, 9], [0, 1, 4], [0, 1, 6]]),
        ("empty graph", 0, True, []),
        ("single vertex", 1, False, []),
        ("negative cycle unreachable from vertex 0", 3, True, [[1, 2, -2], [2, 1, 1]]),
        ("undirected negative edge is a negative cycle", 2, False, [[0, 1, -1]]),
        ("edge endpoint out of range", 2, True, [[0, 2, 1]]),
    ]
    astar_cases = [
        ("open 3x3 corner to corner", ["...", "...", "..."], [0, 0], [2, 2]),
        ("wall forces a detour", ["....", ".##.", ".#..", "...."], [0, 0], [2, 2]),
        ("no path", [".#.", ".#.", ".#."], [0, 0], [0, 2]),
        ("start equals goal", ["..", ".."], [1, 1], [1, 1]),
        ("goal on a wall", ["..", ".#"], [0, 0], [1, 1]),
        ("start on a wall", ["#.", ".."], [0, 0], [1, 1]),
        ("single cell", ["."], [0, 0], [0, 0]),
        ("heuristic points into a dead end", [".......", "..###..", "....#..", "..###..", "......."],
         [2, 3], [2, 5]),
        ("long corridor", [".#...", ".#.#.", ".#.#.", "...#."], [0, 0], [0, 4]),
        ("start out of bounds", ["..", ".."], [2, 0], [0, 0]),
        ("goal out of bounds", ["..", ".."], [0, 0], [0, -1]),
    ]
    for _, g, s, t in astar_cases:
        got = _attempt(astar_grid, g, s, t)
        if got != ERROR:
            assert got == _grid_bfs(g, s, t)
    return {
        "dijkstra": dij,
        "bellman_ford": [{"name": nm, "n": k, "directed": d, "edges": e, "source": s,
                          "distances": _attempt(bellman_ford, k, e, d, s)} for nm, k, d, e, s in bf_cases],
        "floyd_warshall": [{"name": nm, "n": k, "directed": d, "edges": e,
                            "expected": _attempt(floyd_warshall, k, e, d)} for nm, k, d, e in fw_cases],
        "astar": [{"name": nm, "grid": g, "start": s, "goal": t, "expected": _attempt(astar_grid, g, s, t)}
                  for nm, g, s, t in astar_cases],
    }


# ==========================================================================
# Minimum spanning tree
# ==========================================================================

class DisjointSet:
    """Union-find with path compression and union by rank (helper for Kruskal)."""

    def __init__(self, n: int) -> None:
        self.parent, self.rank = list(range(n)), [0] * n

    def find(self, x: int) -> int:
        while self.parent[x] != x:
            self.parent[x] = self.parent[self.parent[x]]  # path halving
            x = self.parent[x]
        return x

    def union(self, a: int, b: int) -> bool:
        ra, rb = self.find(a), self.find(b)
        if ra == rb:
            return False
        if self.rank[ra] < self.rank[rb]:
            ra, rb = rb, ra
        self.parent[rb] = ra
        if self.rank[ra] == self.rank[rb]:
            self.rank[ra] += 1
        return True


def _weighted(edges) -> list[list[int]]:
    return [[e[0], e[1], e[2] if len(e) > 2 else 1] for e in edges]


def kruskal(n: int, edges) -> list[list[int]]:
    """Minimum spanning FOREST, edges in the order Kruskal accepts them.

    Edges are undirected. Sort by weight with a STABLE sort (ties keep input
    order), then accept an edge iff its endpoints are in different sets. Each
    accepted edge is returned exactly as given in the input, ``[u, v, w]`` (w
    defaulting to 1). Self-loops are never accepted. A disconnected graph yields
    a forest of ``n - components`` edges.
    Complexity: O(E log E) time, O(V) extra space.
    """
    validate(n, edges)
    ds = DisjointSet(n)
    return [e for e in sorted(_weighted(edges), key=lambda e: e[2]) if ds.union(e[0], e[1])]


def prim(n: int, edges) -> list[list[int]]:
    """Minimum spanning FOREST by Prim's algorithm (lazy version with a binary heap).

    Grow a tree from the smallest unvisited vertex (0 first); when the heap runs
    dry, restart from the next smallest unvisited vertex, so disconnected graphs
    give a forest like Kruskal. Heap entries are (w, insertion counter, u, v);
    the returned edge is ``[u, v, w]`` with u already in the tree. Only the total
    weight, the edge count and (when the MST is unique) the normalised edge set
    are compared, so heap tie-breaks do not matter.
    Complexity: O(E log E) time, O(V + E) space.
    """
    adj = adjacency(n, _weighted(edges), False)
    in_tree, out, counter = [False] * n, [], 0
    for root in range(n):
        if in_tree[root]:
            continue
        in_tree[root] = True
        heap = []
        for v, w in adj[root]:
            heapq.heappush(heap, (w, counter, root, v))
            counter += 1
        while heap:
            w, _, u, v = heapq.heappop(heap)
            if in_tree[v]:
                continue  # stale entry: v joined the tree through a cheaper edge
            in_tree[v] = True
            out.append([u, v, w])
            for x, wx in adj[v]:
                if not in_tree[x]:
                    heapq.heappush(heap, (wx, counter, v, x))
                    counter += 1
    return out


def normalise_edges(edges) -> list[list[int]]:
    """``[min(u,v), max(u,v), w]`` per edge, list sorted ascending (lexicographic)."""
    return sorted([min(e[0], e[1]), max(e[0], e[1]), e[2]] for e in edges)


def _mst_unique(n: int, edges, size: int, total: int) -> bool:
    """Brute force (tiny graphs only): is there exactly one minimum spanning forest edge SET?"""
    candidates = [e for e in _weighted(edges) if e[0] != e[1]]
    found = set()
    for combo in combinations(range(len(candidates)), size):
        chosen = [candidates[i] for i in combo]
        if sum(e[2] for e in chosen) != total:
            continue
        ds = DisjointSet(n)
        if all(ds.union(e[0], e[1]) for e in chosen):
            found.add(tuple(map(tuple, normalise_edges(chosen))))
    return len(found) == 1


def mst_case(name: str, n: int, edges) -> dict:
    case = {"name": name, "n": n, "edges": edges}
    k = _attempt(kruskal, n, edges)
    if k == ERROR:
        case.update(total_weight=ERROR, edge_count=ERROR, kruskal_edges=ERROR, mst_unique=ERROR,
                    normalised_edges=ERROR)
        assert _attempt(prim, n, edges) == ERROR
        return case
    p = prim(n, edges)
    total = sum(e[2] for e in k)
    assert sum(e[2] for e in p) == total and len(p) == len(k)
    unique = _mst_unique(n, edges, len(k), total)
    if unique:
        assert normalise_edges(p) == normalise_edges(k)
    case.update(total_weight=total, edge_count=len(k), kruskal_edges=k, mst_unique=unique,
                normalised_edges=normalise_edges(k))
    return case


def mst_file() -> dict:
    cases = [
        ("classic, distinct weights", 5, [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 3, 8], [1, 4, 5], [2, 4, 7],
                                          [3, 4, 9]]),
        ("square, all weights equal", 4, [[0, 1, 1], [1, 2, 1], [2, 3, 1], [3, 0, 1]]),
        ("ties keep input order in kruskal", 4, [[2, 3, 1], [0, 1, 1], [1, 2, 2], [0, 2, 2], [0, 3, 5]]),
        ("disconnected gives a forest", 5, [[0, 1, 3], [3, 4, 1]]),
        ("self-loop ignored", 3, [[0, 0, -5], [0, 1, 2], [1, 2, 2]]),
        ("parallel edges keep the cheapest", 2, [[0, 1, 9], [1, 0, 4], [0, 1, 6]]),
        ("negative weights", 4, [[0, 1, -3], [1, 2, -1], [2, 3, 4], [0, 3, 2], [0, 2, 0]]),
        ("empty graph", 0, []),
        ("single vertex", 1, []),
        ("single edge, reversed endpoints", 2, [[1, 0, 7]]),
        ("equal parallel edges", 3, [[0, 1, 2], [0, 1, 2], [1, 2, 3]]),
        ("cheapest edge first found late by prim", 6, [[0, 1, 10], [1, 2, 10], [2, 3, 1], [3, 4, 1], [4, 5, 1],
                                                       [0, 5, 2], [1, 4, 3]]),
        ("edge endpoint out of range", 2, [[0, 2, 1]]),
    ]
    return {"mst": [mst_case(nm, k, e) for nm, k, e in cases]}


# ==========================================================================
# Graph ordering
# ==========================================================================

def topological_sort_kahn(n: int, edges) -> list[int]:
    """Kahn's algorithm; FIFO queue seeded with zero in-degree vertices in ascending id.

    A vertex is appended to the queue the moment its in-degree drops to 0, in the
    order its incoming edges are processed. Cycle (including a self-loop) -> [].
    Complexity: O(V + E).
    """
    adj = adjacency(n, edges, True)
    indegree = [0] * n
    for u in range(n):
        for v, _ in adj[u]:
            indegree[v] += 1
    queue = deque(u for u in range(n) if indegree[u] == 0)
    order = []
    while queue:
        u = queue.popleft()
        order.append(u)
        for v, _ in adj[u]:
            indegree[v] -= 1
            if indegree[v] == 0:
                queue.append(v)
    return order if len(order) == n else []


def topological_sort_dfs(n: int, edges) -> list[int]:
    """Reverse post-order of a DFS. Cycle (including a self-loop) -> [].

    Start DFS from vertices 0, 1, ..., n-1 in ascending order (skipping visited
    ones); inside, visit neighbours in adjacency (edge insertion) order. Append a
    vertex to ``post`` when it FINISHES; the answer is ``post`` reversed. A grey
    (on-stack) neighbour means a back edge, i.e. a cycle.
    Complexity: O(V + E).
    """
    adj = adjacency(n, edges, True)
    colour, post = [0] * n, []

    def visit(u: int) -> bool:  # False if a cycle was found
        colour[u] = 1
        for v, _ in adj[u]:
            if colour[v] == 1 or (colour[v] == 0 and not visit(v)):
                return False
        colour[u] = 2
        post.append(u)
        return True

    for s in range(n):
        if colour[s] == 0 and not visit(s):
            return []
    return post[::-1]


def kosaraju(n: int, edges) -> list[list[int]]:
    """Strongly connected components (normalised: each sorted, list sorted by first element).

    Pass 1: DFS over 0..n-1 recording finish order. Pass 2: DFS on the
    TRANSPOSED graph in decreasing finish time; each tree is one SCC.
    Complexity: O(V + E).
    """
    adj = adjacency(n, edges, True)
    radj: list[list[int]] = [[] for _ in range(n)]
    for u in range(n):
        for v, _ in adj[u]:
            radj[v].append(u)
    seen, finish = [False] * n, []

    def first(u: int) -> None:
        seen[u] = True
        for v, _ in adj[u]:
            if not seen[v]:
                first(v)
        finish.append(u)

    for s in range(n):
        if not seen[s]:
            first(s)
    assigned, groups = [False] * n, []

    def second(u: int, group: list[int]) -> None:
        assigned[u] = True
        group.append(u)
        for v in radj[u]:
            if not assigned[v]:
                second(v, group)

    for u in reversed(finish):
        if not assigned[u]:
            group: list[int] = []
            second(u, group)
            groups.append(group)
    return normalise_groups(groups)


def tarjan(n: int, edges) -> list[list[int]]:
    """Strongly connected components by Tarjan's low-link algorithm (normalised like kosaraju).

    index[u] = discovery time, low[u] = smallest index reachable via tree edges
    plus at most one back edge to a vertex STILL ON THE STACK. When low[u] ==
    index[u], u is the root of an SCC: pop the stack down to u.
    Complexity: O(V + E), one DFS.
    """
    adj = adjacency(n, edges, True)
    index, low = [-1] * n, [0] * n
    on_stack, stack, groups = [False] * n, [], []
    counter = 0

    def visit(u: int) -> None:
        nonlocal counter
        index[u] = low[u] = counter
        counter += 1
        stack.append(u)
        on_stack[u] = True
        for v, _ in adj[u]:
            if index[v] == -1:
                visit(v)
                low[u] = min(low[u], low[v])
            elif on_stack[v]:
                low[u] = min(low[u], index[v])
        if low[u] == index[u]:
            group = []
            while True:
                x = stack.pop()
                on_stack[x] = False
                group.append(x)
                if x == u:
                    break
            groups.append(group)

    for s in range(n):
        if index[s] == -1:
            visit(s)
    return normalise_groups(groups)


def graphordering_file(existing_graph: dict) -> dict:
    topo = []
    for case in copy.deepcopy(existing_graph["topological"]):
        assert topological_sort_kahn(case["n"], case["edges"]) == case["order"]
        topo.append({"name": case["name"], "n": case["n"], "edges": case["edges"],
                     "kahn": case["order"], "dfs": topological_sort_dfs(case["n"], case["edges"])})
    new_topo = [
        ("self-loop is a cycle", 3, [[0, 1], [1, 1], [1, 2]]),
        ("diamond", 4, [[0, 1], [0, 2], [1, 3], [2, 3]]),
        ("two sources, edge order matters", 5, [[3, 4], [1, 4], [3, 0], [1, 2], [0, 2]]),
        ("parallel edges", 3, [[0, 1], [0, 1], [1, 2]]),
        ("empty graph", 0, []),
        ("disconnected chains", 6, [[4, 5], [0, 1], [3, 2]]),
        ("cycle not reachable from 0", 4, [[0, 1], [2, 3], [3, 2]]),
        ("edge endpoint out of range", 2, [[0, 2]]),
    ]
    topo += [{"name": nm, "n": k, "edges": e, "kahn": _attempt(topological_sort_kahn, k, e),
              "dfs": _attempt(topological_sort_dfs, k, e)} for nm, k, e in new_topo]
    for case in topo:  # both orders must be valid topological orders of the same graph
        if case["kahn"] not in ([], ERROR):
            for order in (case["kahn"], case["dfs"]):
                pos = {v: i for i, v in enumerate(order)}
                assert len(order) == case["n"] and all(pos[u] < pos[v] for u, v in case["edges"])

    scc_cases = [
        ("classic", 8, [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 5], [5, 3], [6, 5], [6, 7], [7, 6]]),
        ("dag gives singletons", 4, [[0, 1], [0, 2], [1, 3], [2, 3]]),
        ("one big cycle", 5, [[0, 1], [1, 2], [2, 3], [3, 4], [4, 0]]),
        ("empty graph", 0, []),
        ("isolated vertices", 3, []),
        ("self-loop is still a singleton", 2, [[0, 0], [0, 1]]),
        ("two cycles joined one way", 6, [[3, 4], [4, 3], [0, 1], [1, 2], [2, 0], [2, 3], [5, 5]]),
        ("components discovered from high vertex", 5, [[4, 2], [2, 4], [1, 3], [3, 1], [0, 4]]),
        ("edge endpoint out of range", 2, [[0, 2]]),
    ]
    scc = []
    for nm, k, e in scc_cases:
        a, b = _attempt(kosaraju, k, e), _attempt(tarjan, k, e)
        assert a == b
        scc.append({"name": nm, "n": k, "edges": e, "expected": a})
    return {"topological": topo, "strongly_connected_components": scc}


# ==========================================================================
# Entry point called by tools/generate_fixtures.py: build_dsa()
# ==========================================================================

def _add_keys(payload: dict, new: dict, where: str) -> None:
    for key, value in new.items():
        if key in payload:
            raise SystemExit(f"algorithms_core: key {key!r} already exists in {where}")
        payload[key] = value


def extend(files: dict[str, dict]) -> None:
    """Add sorting/searching keys and the four graph category files (never changes existing keys)."""
    sorting = files["algorithms/sorting.json"]
    for case in sorting["cases"]:  # the existing shared cases must pass every sort
        for name, fn in SORTS.items():
            assert fn(case["input"]) == case["expected"], (name, case["name"])
    _add_keys(sorting, sorting_extension(), "algorithms/sorting.json")

    searching = files["algorithms/searching.json"]
    for case in searching["cases"]:
        for fn in (binary_search, jump_search, interpolation_search, exponential_search):
            assert fn(case["array"], case["target"]) == case["binary_search"], fn.__name__
        assert lower_bound(case["array"], case["target"]) == case["lower_bound"]
    _add_keys(searching, searching_extension(), "algorithms/searching.json")

    graph = files["algorithms/graph.json"]
    for rel, payload in (("algorithms/graphtraversal.json", graphtraversal_file(graph)),
                         ("algorithms/shortestpath.json", shortestpath_file(graph)),
                         ("algorithms/minimumspanningtree.json", mst_file()),
                         ("algorithms/graphordering.json", graphordering_file(graph))):
        if rel in files:
            raise SystemExit(f"algorithms_core: {rel} already exists")
        files[rel] = payload
