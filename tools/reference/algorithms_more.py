"""Reference implementations for the "more algorithms" part of the DSA catalogue.

Categories covered (see /home/user/spec/algorithms_more.md for the implementer contract):

* dynamicprogramming (new keys only): lis, edit_distance, matrix_chain
* greedy: activity_selection, fractional_knapsack, huffman, job_sequencing
* backtracking: n_queens, sudoku, permutations, subsets, rat_in_maze
* divideandconquer: inversions (merge sort), quickselect, closest_pair, strassen
* twopointers (new key only): three_sum
* slidingwindow: max_sum_subarray, longest_substring_without_repeats, minimum_window_substring
* stringmatching: search (naive, KMP, Rabin-Karp, Z), prefix_function, rabin_karp_hash,
  z_array, manacher
* bitmanipulation: count_set_bits, is_power_of_two, single_number, bitmask_subsets
* math: gcd_lcm, sieve, fast_power, mod_inverse

Why the code looks the way it does
----------------------------------
Six languages replay the fixtures produced here, so every function below is written to be
*audited*, not to be fast. Wherever an algorithm could legitimately return one of several
answers (which LIS, which parenthesisation, which Huffman code...), the tie-break is spelled
out in a comment and in the spec, and the reference implements exactly that tie-break.

``extend(files)`` is called by ``tools/generate_fixtures.py::build_dsa``. It only ever adds
NEW files or NEW top-level keys; it never touches an existing key.

Failures are modelled with ``ValueError``; the fixture writes them as ``"error"``.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations

import heapq
import itertools
import random

ERROR = "error"


def _run(fn, *args):
    """Call ``fn`` and turn a ValueError into the fixture's ``"error"`` marker."""
    try:
        return fn(*args)
    except ValueError:
        return ERROR


# ==========================================================================
# Dynamic programming
# ==========================================================================
def lis_length(nums):
    """Length of the longest STRICTLY increasing subsequence. O(n log n) patience sorting.

    ``tails[k]`` is the smallest possible tail of an increasing subsequence of length k+1.
    Using bisect_left (lower bound) keeps the subsequence strictly increasing: an equal value
    replaces the tail instead of extending it.
    """
    from bisect import bisect_left

    tails = []
    for x in nums:
        k = bisect_left(tails, x)
        if k == len(tails):
            tails.append(x)
        else:
            tails[k] = x
    return len(tails)


def lis_sequence(nums):
    """The canonical LIS: the one whose list of INDICES is lexicographically smallest.

    Equivalently: at every step take the earliest element that can still be extended to a
    longest subsequence. ``best[i]`` = length of the longest strictly increasing subsequence
    that STARTS at i (computed right to left, O(n^2)).
    """
    n = len(nums)
    best = [1] * n
    for i in range(n - 1, -1, -1):
        for j in range(i + 1, n):
            if nums[j] > nums[i]:
                best[i] = max(best[i], best[j] + 1)
    need = max(best, default=0)
    out, prev = [], None
    for i in range(n):
        if need == 0:
            break
        if best[i] == need and (prev is None or nums[i] > prev):
            out.append(nums[i])
            prev, need = nums[i], need - 1
    return out


def edit_distance(a, b):
    """Levenshtein distance: unit cost insert, delete, substitute. Case-sensitive. O(len(a)*len(b))."""
    prev = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        cur = [i] + [0] * len(b)
        for j in range(1, len(b) + 1):
            cost = 0 if a[i - 1] == b[j - 1] else 1
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
        prev = cur
    return prev[len(b)]


def matrix_chain(dims):
    """Minimum scalar multiplications for the chain A1..An where Ai is dims[i-1] x dims[i].

    Returns ``{"cost": int, "parenthesization": str}``. Tie-break: for every sub-chain the
    SMALLEST split point k that reaches the minimum is kept (scan k upwards, replace only on a
    strictly smaller cost). Every product of two or more matrices is wrapped in parentheses;
    a single matrix is just its name, e.g. "((A1A2)A3)".
    """
    if len(dims) < 2 or any(d <= 0 for d in dims):
        raise ValueError("need at least one matrix and positive dimensions")
    n = len(dims) - 1
    cost = [[0] * (n + 1) for _ in range(n + 1)]
    split = [[0] * (n + 1) for _ in range(n + 1)]
    for length in range(2, n + 1):
        for i in range(1, n - length + 2):
            j = i + length - 1
            cost[i][j] = None
            for k in range(i, j):
                c = cost[i][k] + cost[k + 1][j] + dims[i - 1] * dims[k] * dims[j]
                if cost[i][j] is None or c < cost[i][j]:
                    cost[i][j], split[i][j] = c, k

    def paren(i, j):
        if i == j:
            return f"A{i}"
        return "(" + paren(i, split[i][j]) + paren(split[i][j] + 1, j) + ")"

    return {"cost": cost[1][n], "parenthesization": paren(1, n)}


# ==========================================================================
# Greedy
# ==========================================================================
def activity_selection(activities):
    """Maximum set of non-overlapping activities; returns their ORIGINAL indices in pick order.

    Activities are [start, finish] with start <= finish. Two activities are compatible when the
    next one starts at or after the previous one finishes (touching is fine). Sort key is
    (finish, start, index), which makes the greedy pick unique.
    """
    for s, f in activities:
        if s > f:
            raise ValueError("start after finish")
    order = sorted(range(len(activities)), key=lambda i: (activities[i][1], activities[i][0], i))
    chosen, last_finish = [], None
    for i in order:
        s, f = activities[i]
        if last_finish is None or s >= last_finish:
            chosen.append(i)
            last_finish = f
    return chosen


def fractional_knapsack(weights, values, capacity):
    """Best total value when items may be split. Greedy by value/weight ratio. Returns a float.

    Ratios are compared by cross-multiplication (v1*w2 vs v2*w1) so the ORDER is exact; ties
    keep the lower index (the total does not depend on it).
    """
    from functools import cmp_to_key

    if len(weights) != len(values) or capacity < 0:
        raise ValueError("bad input")
    if any(w <= 0 for w in weights) or any(v < 0 for v in values):
        raise ValueError("weights must be > 0, values >= 0")

    def by_ratio_desc(i, j):
        left, right = values[i] * weights[j], values[j] * weights[i]
        if left != right:
            return -1 if left > right else 1
        return i - j

    total, room = 0.0, capacity
    for i in sorted(range(len(weights)), key=cmp_to_key(by_ratio_desc)):
        if room == 0:
            break
        take = min(weights[i], room)
        total += values[i] * take / weights[i]
        room -= take
    return total


def huffman_codes(freqs):
    """Huffman codes for ``freqs`` = list of [symbol, frequency]; returns [[symbol, code], ...].

    Canonical tie-break: every node gets a creation number (leaves 0..n-1 in input order,
    internal nodes n, n+1, ... in the order they are made). The min-heap is keyed by
    (frequency, creation number), which is a total order, so the tree is unique. The first
    node popped becomes the LEFT child (bit "0"), the second the RIGHT child (bit "1").
    A single symbol gets the code "0". The output keeps the input order of the symbols.
    """
    if not freqs:
        raise ValueError("no symbols")
    symbols = [s for s, _ in freqs]
    if len(set(symbols)) != len(symbols) or any(f <= 0 for _, f in freqs):
        raise ValueError("duplicate symbol or non-positive frequency")
    if len(freqs) == 1:
        return [[symbols[0], "0"]]
    # node = (freq, creation, symbol_or_None, left, right)
    heap = [(f, i, s, None, None) for i, (s, f) in enumerate(freqs)]
    heapq.heapify(heap)
    next_id = len(freqs)
    while len(heap) > 1:
        a = heapq.heappop(heap)
        b = heapq.heappop(heap)
        heapq.heappush(heap, (a[0] + b[0], next_id, None, a, b))
        next_id += 1
    codes = {}

    def walk(node, prefix):
        if node[2] is not None:
            codes[node[2]] = prefix
            return
        walk(node[3], prefix + "0")
        walk(node[4], prefix + "1")

    walk(heap[0], "")
    return [[s, codes[s]] for s in symbols]


def huffman_total_bits(freqs, codes):
    lengths = {s: len(c) for s, c in codes}
    return sum(f * lengths[s] for s, f in freqs)


def job_sequencing(jobs):
    """Jobs are [id, deadline, profit]; each takes one unit slot; slot t covers time (t-1, t].

    Greedy: sort by profit descending, ties by input index; put each job in the LATEST free
    slot <= its deadline, skip it if none is free. Returns
    {"profit": int, "count": int, "schedule": [ids of filled slots in slot order]}.
    """
    if any(d < 1 or p < 0 for _, d, p in jobs):
        raise ValueError("deadline must be >= 1 and profit >= 0")
    max_deadline = max((d for _, d, _ in jobs), default=0)
    slots = [None] * (max_deadline + 1)  # index 0 unused
    for i in sorted(range(len(jobs)), key=lambda i: (-jobs[i][2], i)):
        _, d, _ = jobs[i]
        for t in range(d, 0, -1):
            if slots[t] is None:
                slots[t] = i
                break
    filled = [i for i in slots[1:] if i is not None]
    return {"profit": sum(jobs[i][2] for i in filled), "count": len(filled),
            "schedule": [jobs[i][0] for i in filled]}


# ==========================================================================
# Backtracking
# ==========================================================================
def n_queens_solutions(n):
    """All solutions as lists of column indices per row, in lexicographic order (row 0 first).

    Trying columns 0..n-1 in each row yields lexicographic order directly. n == 0 has one
    solution, the empty board []. n < 0 is an error.
    """
    if n < 0:
        raise ValueError("n must be >= 0")
    out, cols = [], []

    def place(row):
        if row == n:
            out.append(list(cols))
            return
        for c in range(n):
            if all(c != pc and abs(c - pc) != row - pr for pr, pc in enumerate(cols)):
                cols.append(c)
                place(row + 1)
                cols.pop()

    place(0)
    return out


def n_queens_count(n):
    return len(n_queens_solutions(n))


def _sudoku_ok(g, r, c, v):
    for k in range(9):
        if g[r][k] == v or g[k][c] == v:
            return False
    br, bc = 3 * (r // 3), 3 * (c // 3)
    return all(g[br + i][bc + j] != v for i in range(3) for j in range(3))


def sudoku_solve(grid):
    """Solve a 9x9 sudoku (0 = empty). Returns the solved grid or raises ValueError.

    Errors: not 9 rows of 9 ints in 0..9, givens that already clash, or no solution.
    Search order: empty cells in row-major order, digits 1..9 ascending, so a puzzle with
    several solutions returns the first one in that order (fixtures only use unique puzzles).
    """
    if len(grid) != 9 or any(len(row) != 9 for row in grid):
        raise ValueError("grid must be 9x9")
    if any(not (0 <= v <= 9) for row in grid for v in row):
        raise ValueError("cells must be 0..9")
    g = [list(row) for row in grid]
    for r in range(9):
        for c in range(9):
            v = g[r][c]
            if v:
                g[r][c] = 0
                if not _sudoku_ok(g, r, c, v):
                    raise ValueError("givens clash")
                g[r][c] = v
    empties = [(r, c) for r in range(9) for c in range(9) if g[r][c] == 0]

    def fill(k):
        if k == len(empties):
            return True
        r, c = empties[k]
        for v in range(1, 10):
            if _sudoku_ok(g, r, c, v):
                g[r][c] = v
                if fill(k + 1):
                    return True
        g[r][c] = 0
        return False

    if not fill(0):
        raise ValueError("no solution")
    return g


def permutations(items):
    """All len(items)! permutations, generated by choosing unused POSITIONS in increasing order.

    That is lexicographic order of the index sequences, so for sorted distinct input it is
    plain lexicographic order. Duplicated values are NOT merged. [] -> [[]].
    """
    out, used, cur = [], [False] * len(items), []

    def go():
        if len(cur) == len(items):
            out.append(list(cur))
            return
        for i, x in enumerate(items):
            if not used[i]:
                used[i] = True
                cur.append(x)
                go()
                cur.pop()
                used[i] = False

    go()
    return out


def subsets(items):
    """All 2^n subsets in backtracking (pre-order) order: emit the current subset, then extend
    it with each later index in increasing order. [1,2,3] -> [], [1], [1,2], [1,2,3], [1,3],
    [2], [2,3], [3]. Elements keep input order; duplicates are not merged."""
    out, cur = [], []

    def go(start):
        out.append(list(cur))
        for i in range(start, len(items)):
            cur.append(items[i])
            go(i + 1)
            cur.pop()

    go(0)
    return out


def rat_in_maze(grid):
    """All simple paths from the top-left to the bottom-right cell through open cells (1).

    Moves: D (row+1), L (col-1), R (col+1), U (row-1), tried in that order, which is also
    alphabetical, so the paths come out sorted. A cell is used at most once per path.
    Blocked start or end -> []. 1x1 open grid -> [""]. Empty/ragged grid or a value other
    than 0/1 -> error.
    """
    if not grid or not grid[0] or any(len(r) != len(grid[0]) for r in grid):
        raise ValueError("grid must be a non-empty rectangle")
    if any(v not in (0, 1) for r in grid for v in r):
        raise ValueError("cells must be 0 or 1")
    rows, cols = len(grid), len(grid[0])
    moves = [("D", 1, 0), ("L", 0, -1), ("R", 0, 1), ("U", -1, 0)]
    seen = [[False] * cols for _ in range(rows)]
    out, path = [], []

    def go(r, c):
        if (r, c) == (rows - 1, cols - 1):
            out.append("".join(path))
            return
        seen[r][c] = True
        for name, dr, dc in moves:
            nr, nc = r + dr, c + dc
            if 0 <= nr < rows and 0 <= nc < cols and grid[nr][nc] == 1 and not seen[nr][nc]:
                path.append(name)
                go(nr, nc)
                path.pop()
        seen[r][c] = False

    if grid[0][0] == 1 and grid[rows - 1][cols - 1] == 1:
        go(0, 0)
    return sorted(out)


# ==========================================================================
# Divide and conquer
# ==========================================================================
def merge_sort_count_inversions(items):
    """Returns {"sorted": [...], "inversions": number of pairs i<j with items[i] > items[j]}.

    Equal values are NOT an inversion: on a tie the merge takes from the LEFT half first.
    """
    def rec(a):
        if len(a) <= 1:
            return list(a), 0
        mid = len(a) // 2
        left, x = rec(a[:mid])
        right, y = rec(a[mid:])
        merged, inv, i, j = [], x + y, 0, 0
        while i < len(left) and j < len(right):
            if left[i] <= right[j]:
                merged.append(left[i])
                i += 1
            else:
                merged.append(right[j])
                inv += len(left) - i  # every remaining left value is greater than right[j]
                j += 1
        merged += left[i:] + right[j:]
        return merged, inv

    s, inv = rec(list(items))
    return {"sorted": s, "inversions": inv}


def quickselect(items, k):
    """k-th smallest value, k is 1-BASED (k=1 is the minimum). Duplicates count separately.

    Lomuto partition with the last element as pivot on a copy; the pivot choice does not
    change the answer, only the running time.
    """
    if not 1 <= k <= len(items):
        raise ValueError("k out of range")
    a, lo, hi, target = list(items), 0, len(items) - 1, k - 1
    while True:
        pivot, store = a[hi], lo
        for i in range(lo, hi):
            if a[i] < pivot:
                a[i], a[store] = a[store], a[i]
                store += 1
        a[store], a[hi] = a[hi], a[store]
        if store == target:
            return a[store]
        if store < target:
            lo = store + 1
        else:
            hi = store - 1


def closest_pair(points):
    """SQUARED Euclidean distance of the closest pair of integer points (an exact integer).

    Classic O(n log n): sort by x, recurse on halves, check the strip of width d around the
    split line sorted by y. Fewer than two points -> error. Duplicate points -> 0.
    """
    if len(points) < 2:
        raise ValueError("need two points")
    pts = sorted((p[0], p[1]) for p in points)

    def d2(p, q):
        return (p[0] - q[0]) ** 2 + (p[1] - q[1]) ** 2

    def rec(lo, hi):  # pts[lo:hi], at least 2 points
        if hi - lo <= 3:
            return min(d2(pts[i], pts[j]) for i in range(lo, hi) for j in range(i + 1, hi))
        mid = (lo + hi) // 2
        mx = pts[mid][0]
        best = min(rec(lo, mid), rec(mid, hi))
        strip = sorted((p for p in pts[lo:hi] if (p[0] - mx) ** 2 < best), key=lambda p: p[1])
        for i in range(len(strip)):
            for j in range(i + 1, len(strip)):
                if (strip[j][1] - strip[i][1]) ** 2 >= best:
                    break
                best = min(best, d2(strip[i], strip[j]))
        return best

    return rec(0, len(pts))


def _check_matrix(m):
    if not m or not m[0] or any(len(r) != len(m[0]) for r in m):
        raise ValueError("matrix must be a non-empty rectangle")


def strassen(a, b):
    """Product a x b of integer matrices with Strassen's 7-multiplication recursion.

    Both operands are zero-padded to the same power-of-two size s >= max(all dimensions);
    the result is cut back to rows(a) x cols(b). Errors: empty/ragged matrix, cols(a) != rows(b).
    """
    _check_matrix(a)
    _check_matrix(b)
    if len(a[0]) != len(b):
        raise ValueError("inner dimensions differ")
    size = 1
    while size < max(len(a), len(a[0]), len(b[0])):
        size *= 2

    def pad(m):
        return [list(r) + [0] * (size - len(r)) for r in m] + [[0] * size for _ in range(size - len(m))]

    def add(x, y):
        return [[p + q for p, q in zip(r, s)] for r, s in zip(x, y)]

    def sub(x, y):
        return [[p - q for p, q in zip(r, s)] for r, s in zip(x, y)]

    def rec(x, y):
        n = len(x)
        if n == 1:
            return [[x[0][0] * y[0][0]]]
        h = n // 2

        def q(m, r, c):
            return [row[c * h:(c + 1) * h] for row in m[r * h:(r + 1) * h]]

        a11, a12, a21, a22 = q(x, 0, 0), q(x, 0, 1), q(x, 1, 0), q(x, 1, 1)
        b11, b12, b21, b22 = q(y, 0, 0), q(y, 0, 1), q(y, 1, 0), q(y, 1, 1)
        m1 = rec(add(a11, a22), add(b11, b22))
        m2 = rec(add(a21, a22), b11)
        m3 = rec(a11, sub(b12, b22))
        m4 = rec(a22, sub(b21, b11))
        m5 = rec(add(a11, a12), b22)
        m6 = rec(sub(a21, a11), add(b11, b12))
        m7 = rec(sub(a12, a22), add(b21, b22))
        c11 = add(sub(add(m1, m4), m5), m7)
        c12 = add(m3, m5)
        c21 = add(m2, m4)
        c22 = add(add(sub(m1, m2), m3), m6)
        return [l + r for l, r in zip(c11, c12)] + [l + r for l, r in zip(c21, c22)]

    full = rec(pad(a), pad(b))
    return [row[:len(b[0])] for row in full[:len(a)]]


def naive_multiply(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(len(b))) for j in range(len(b[0]))] for i in range(len(a))]


# ==========================================================================
# Two pointers
# ==========================================================================
def three_sum(nums, target):
    """All DISTINCT value triplets [a, b, c] (a <= b <= c) with a + b + c == target.

    Sorted list of sorted triplets. Sort, fix i, two pointers on the rest, skipping repeated
    values so each value triplet appears once.
    """
    a, out = sorted(nums), []
    for i in range(len(a) - 2):
        if i > 0 and a[i] == a[i - 1]:
            continue
        lo, hi = i + 1, len(a) - 1
        while lo < hi:
            s = a[i] + a[lo] + a[hi]
            if s < target:
                lo += 1
            elif s > target:
                hi -= 1
            else:
                out.append([a[i], a[lo], a[hi]])
                lo += 1
                while lo < hi and a[lo] == a[lo - 1]:
                    lo += 1
                hi -= 1
    return out


# ==========================================================================
# Sliding window
# ==========================================================================
def max_sum_subarray(nums, k):
    """Largest sum of a contiguous window of exactly k elements. 1 <= k <= len(nums) else error."""
    if not 1 <= k <= len(nums):
        raise ValueError("k out of range")
    window = sum(nums[:k])
    best = window
    for i in range(k, len(nums)):
        window += nums[i] - nums[i - k]
        best = max(best, window)
    return best


def longest_substring_without_repeats(s):
    """Longest substring with all characters distinct; LEFTMOST one on ties ("" for "")."""
    last, start, best_start, best_len = {}, 0, 0, 0
    for i, ch in enumerate(s):
        if ch in last and last[ch] >= start:
            start = last[ch] + 1
        last[ch] = i
        if i - start + 1 > best_len:  # strict: keeps the leftmost window on ties
            best_start, best_len = start, i - start + 1
    return s[best_start:best_start + best_len]


def minimum_window_substring(s, t):
    """Shortest substring of s containing every character of t WITH multiplicity.

    Leftmost on ties; "" when none exists or t is empty. Case-sensitive.
    """
    if not t:
        return ""
    need = {}
    for ch in t:
        need[ch] = need.get(ch, 0) + 1
    missing, left, best = len(t), 0, None
    for right, ch in enumerate(s):
        if need.get(ch, 0) > 0:
            missing -= 1
        need[ch] = need.get(ch, 0) - 1
        while missing == 0:
            if best is None or right - left + 1 < best[1] - best[0]:
                best = (left, right + 1)
            need[s[left]] += 1
            if need[s[left]] > 0:
                missing += 1
            left += 1
    return "" if best is None else s[best[0]:best[1]]


# ==========================================================================
# String matching
# ==========================================================================
RK_BASE = 256
RK_MOD = 1_000_000_007  # prime; hash * 256 + 255 < 2^53, so R doubles stay exact


def naive_search(text, pattern):
    """All start indices where pattern occurs in text (overlapping). Empty pattern -> error."""
    if not pattern:
        raise ValueError("empty pattern")
    m = len(pattern)
    return [i for i in range(len(text) - m + 1) if text[i:i + m] == pattern]


def prefix_function(pattern):
    """KMP failure function: pi[i] = length of the longest PROPER prefix of pattern[:i+1]
    that is also a suffix of it. pi[0] = 0. "" -> []."""
    pi = [0] * len(pattern)
    k = 0
    for i in range(1, len(pattern)):
        while k > 0 and pattern[i] != pattern[k]:
            k = pi[k - 1]
        if pattern[i] == pattern[k]:
            k += 1
        pi[i] = k
    return pi


def kmp_search(text, pattern):
    if not pattern:
        raise ValueError("empty pattern")
    pi, out, k = prefix_function(pattern), [], 0
    for i, ch in enumerate(text):
        while k > 0 and ch != pattern[k]:
            k = pi[k - 1]
        if ch == pattern[k]:
            k += 1
        if k == len(pattern):
            out.append(i - k + 1)
            k = pi[k - 1]  # fall back so overlapping matches are found
    return out


def rabin_karp_hash(s):
    """Polynomial hash, Horner form: h = (h * 256 + code(ch)) mod 1_000_000_007, h("") = 0."""
    h = 0
    for ch in s:
        h = (h * RK_BASE + ord(ch)) % RK_MOD
    return h


def rabin_karp_search(text, pattern):
    """Rolling-hash search. A hash hit is only a CANDIDATE: it is verified character by
    character, because different strings can share a hash (see the collision fixture)."""
    if not pattern:
        raise ValueError("empty pattern")
    m, n = len(pattern), len(text)
    if m > n:
        return []
    high = pow(RK_BASE, m - 1, RK_MOD)  # weight of the window's first character
    ph, th = rabin_karp_hash(pattern), rabin_karp_hash(text[:m])
    out = []
    for i in range(n - m + 1):
        if th == ph and text[i:i + m] == pattern:
            out.append(i)
        if i + m < n:
            th = (th - ord(text[i]) * high) % RK_MOD
            th = (th * RK_BASE + ord(text[i + m])) % RK_MOD
    return out


def z_array(s):
    """z[i] = length of the longest common prefix of s and s[i:]. By this definition z[0] = len(s)."""
    n = len(s)
    z = [0] * n
    if n:
        z[0] = n
    left = right = 0  # [left, right) is the rightmost window known to match a prefix
    for i in range(1, n):
        if i < right:
            z[i] = min(right - i, z[i - left])
        while i + z[i] < n and s[z[i]] == s[i + z[i]]:
            z[i] += 1
        if i + z[i] > right:
            left, right = i, i + z[i]
    return z


def z_search(text, pattern):
    """Search via the Z-array of pattern + text (no separator: z is capped by comparing >= m)."""
    if not pattern:
        raise ValueError("empty pattern")
    m = len(pattern)
    z = z_array(pattern + text)
    return [i - m for i in range(m, m + len(text) - m + 1) if z[i] >= m]


def manacher(s):
    """Longest palindromic substring in O(n); LEFTMOST one on ties; "" -> "".

    Runs on t = "#a#b#...#" so even and odd palindromes both have a centre in t; p[i] is the
    radius of the palindrome centred at t[i], which equals its length in the original string,
    and it starts at (i - p[i]) // 2 in s. Bounds checks replace the usual ^/$ sentinels.
    """
    if not s:
        return ""
    t = "#" + "#".join(s) + "#"
    p = [0] * len(t)
    center = right = 0
    for i in range(len(t)):
        if i < right:
            p[i] = min(right - i, p[2 * center - i])
        while i - p[i] - 1 >= 0 and i + p[i] + 1 < len(t) and t[i - p[i] - 1] == t[i + p[i] + 1]:
            p[i] += 1
        if i + p[i] > right:
            center, right = i, i + p[i]
    best_len, best_start = 0, 0
    for i, radius in enumerate(p):
        start = (i - radius) // 2
        if radius > best_len or (radius == best_len and start < best_start):
            best_len, best_start = radius, start
    return s[best_start:best_start + best_len]


# ==========================================================================
# Bit manipulation
# ==========================================================================
INT31 = 2 ** 31


def count_set_bits(n):
    """Popcount via Kernighan's trick (n &= n - 1 clears the lowest set bit). 0 <= n < 2^31."""
    if not 0 <= n < INT31:
        raise ValueError("n must be in [0, 2^31)")
    count = 0
    while n:
        n &= n - 1
        count += 1
    return count


def is_power_of_two(n):
    """True when n > 0 and exactly one bit is set: n & (n - 1) == 0. Inputs are 32-bit signed."""
    return n > 0 and n & (n - 1) == 0


def single_number(nums):
    """XOR of everything: pairs cancel (x ^ x = 0), the lonely value survives. Empty -> error."""
    if not nums:
        raise ValueError("empty input")
    acc = 0
    for x in nums:
        acc ^= x
    return acc


def bitmask_subsets(items):
    """All subsets in MASK order: mask = 0 .. 2^n - 1, items[i] is in the subset when bit i is
    set; elements listed in index order. More than 20 items -> error (2^21 lists is too many)."""
    n = len(items)
    if n > 20:
        raise ValueError("too many items")
    return [[items[i] for i in range(n) if mask >> i & 1] for mask in range(1 << n)]


# ==========================================================================
# Math
# ==========================================================================
def gcd(a, b):
    """Euclid on absolute values; always >= 0; gcd(0, 0) = 0."""
    a, b = abs(a), abs(b)
    while b:
        a, b = b, a % b
    return a


def lcm(a, b):
    """|a * b| / gcd(a, b), always >= 0; lcm(0, x) = 0. Divide before multiplying to avoid overflow."""
    if a == 0 or b == 0:
        return 0
    return abs(a) // gcd(a, b) * abs(b)


def sieve(n):
    """Primes <= n by the sieve of Eratosthenes, ascending. n < 2 -> []."""
    if n < 2:
        return []
    is_prime = [True] * (n + 1)
    is_prime[0] = is_prime[1] = False
    p = 2
    while p * p <= n:
        if is_prime[p]:
            for q in range(p * p, n + 1, p):  # smaller multiples were crossed out by smaller primes
                is_prime[q] = False
        p += 1
    return [i for i in range(n + 1) if is_prime[i]]


FAST_POWER_MAX_MOD = 94_906_265  # (mod - 1)^2 < 2^53, so the products stay exact in R doubles


def fast_power(base, exp, mod):
    """base^exp mod mod by square-and-multiply. Result in [0, mod). 0^0 = 1 (so mod 1 -> 0).

    Errors: exp < 0, mod < 1, mod > 94_906_265.
    """
    if exp < 0 or mod < 1 or mod > FAST_POWER_MAX_MOD:
        raise ValueError("bad exponent or modulus")
    result, b = 1 % mod, base % mod  # Python % already maps negative bases into [0, mod)
    while exp:
        if exp & 1:
            result = result * b % mod
        b = b * b % mod
        exp >>= 1
    return result


def mod_inverse(a, m):
    """x in [1, m) with a * x = 1 (mod m), by the extended Euclidean algorithm.

    Errors: m < 2, or gcd(a, m) != 1 (no inverse exists). Negative a is reduced mod m first.
    """
    if m < 2:
        raise ValueError("modulus must be >= 2")
    old_r, r = a % m, m
    old_s, s = 1, 0
    while r:
        q = old_r // r
        old_r, r = r, old_r - q * r
        old_s, s = s, old_s - q * s
    if old_r != 1:
        raise ValueError("no inverse")
    return old_s % m


# ==========================================================================
# Fixture builders
# ==========================================================================
def dp_new_keys():
    lis_inputs = [
        ("empty", []), ("single", [5]), ("classic", [10, 9, 2, 5, 3, 7, 101, 18]),
        ("dips", [0, 1, 0, 3, 2, 3]), ("all equal is strict", [7, 7, 7, 7]),
        ("strictly decreasing", [5, 4, 3, 2, 1]), ("already increasing", [1, 2, 3, 4, 5]),
        ("negatives", [-3, -1, -2, 0, -5, 2]), ("earliest elements win", [3, 10, 2, 1, 20]),
        ("several optimal answers", [50, 3, 10, 7, 40, 80]),
        ("duplicates inside", [1, 3, 3, 2, 2, 4, 4, 5]),
    ]
    ed_inputs = [("kitten", "sitting"), ("", ""), ("", "abc"), ("abc", ""), ("horse", "ros"),
                 ("intention", "execution"), ("same", "same"), ("a", "b"), ("flaw", "lawn"),
                 ("A", "a"), ("abcdef", "azced"), ("sunday", "saturday")]
    mc_inputs = [
        ("single matrix", [10, 20]), ("two matrices", [10, 20, 30]),
        ("classic four", [40, 20, 30, 10, 30]), ("increasing", [10, 20, 30, 40, 30]),
        ("CLRS six", [30, 35, 15, 5, 10, 20, 25]), ("tie picks smallest split", [10, 10, 10, 10]),
        ("tie everywhere", [2, 2, 2, 2, 2]), ("too short", [5]), ("empty", []),
        ("zero dimension", [10, 0, 5]),
        # Past bug: A2A3 alone costs 2^66, which wraps to 0 in 64 bits and then looks cheapest.
        ("the losing split costs 2^66", [1, 4_194_304, 4_194_304, 4_194_304]),
    ]
    mc_cases = []
    for name, dims in mc_inputs:
        r = _run(matrix_chain, dims)
        mc_cases.append({"name": name, "dims": dims,
                         "cost": r if r == ERROR else r["cost"],
                         "parenthesization": r if r == ERROR else r["parenthesization"]})
    return {
        "lis": [{"name": n, "array": a, "length": lis_length(a), "sequence": lis_sequence(a)}
                for n, a in lis_inputs],
        "edit_distance": [{"a": a, "b": b, "expected": edit_distance(a, b)} for a, b in ed_inputs],
        "matrix_chain": mc_cases,
    }


def three_sum_cases():
    data = [
        ("classic", [-1, 0, 1, 2, -1, -4], 0), ("empty", [], 0), ("too short", [0, 0], 0),
        ("all zeros", [0, 0, 0, 0], 0), ("no answer", [1, 2, -2, -1], 0),
        ("many duplicates", [-2, 0, 0, 2, 2, -2, 1, -1, 1, -1], 0),
        ("non-zero target", [1, 2, 3, 4, 5, 6], 10), ("negative target", [-5, -3, -1, 0, 2, 4], -4),
        ("mixed", [-4, -2, -2, -2, 0, 1, 2, 2, 2, 3, 3, 4, 4, 6, 6], 0),
    ]
    return [{"name": n, "array": a, "target": t, "expected": three_sum(a, t)} for n, a, t in data]


def greedy_cases():
    acts = [
        ("classic", [[1, 4], [3, 5], [0, 6], [5, 7], [3, 9], [5, 9], [6, 10], [8, 11], [8, 12], [2, 14], [12, 16]]),
        ("empty", []), ("single", [[2, 3]]),
        ("touching is compatible", [[1, 2], [2, 3], [3, 4]]),
        ("ties by start then index", [[1, 3], [0, 3], [3, 3], [2, 3]]),
        ("identical intervals", [[0, 5], [0, 5], [5, 6], [5, 6]]),
        ("unsorted input", [[5, 9], [1, 2], [3, 4], [0, 6], [5, 7], [8, 9]]),
        ("zero length activities", [[2, 2], [2, 2], [1, 2], [2, 3]]),
        ("negative times", [[-5, -3], [-4, -1], [-3, 0], [0, 2]]),
        ("start after finish is an error", [[1, 3], [4, 2]]),
    ]
    fk = [
        ("classic", [10, 20, 30], [60, 100, 120], 50), ("capacity zero", [1, 2], [10, 20], 0),
        ("empty", [], [], 10), ("everything fits", [1, 2, 3], [6, 10, 12], 100),
        ("one item split", [5], [10], 4), ("thirds", [3], [10], 1),
        ("equal ratios", [2, 4, 6], [4, 8, 12], 7), ("zero value item", [3, 2], [0, 5], 4),
        ("unsorted ratios", [4, 1, 3, 2], [8, 7, 9, 1], 5),
        ("zero weight is an error", [0, 2], [5, 5], 3), ("negative capacity is an error", [1], [1], -1),
        ("length mismatch is an error", [1, 2], [1], 3), ("negative value is an error", [1], [-1], 1),
    ]
    hf = [
        ("CLRS", [["a", 45], ["b", 13], ["c", 12], ["d", 16], ["e", 9], ["f", 5]]),
        ("single symbol", [["x", 7]]), ("two symbols", [["a", 3], ["b", 1]]),
        ("all equal", [["a", 1], ["b", 1], ["c", 1], ["d", 1]]),
        ("leaf ties with merged node", [["a", 1], ["b", 1], ["c", 2]]),
        ("input order matters on ties", [["c", 2], ["b", 1], ["a", 1]]),
        ("skewed", [["a", 1], ["b", 2], ["c", 4], ["d", 8], ["e", 16]]),
        ("abracadabra", [["a", 5], ["b", 2], ["r", 2], ["c", 1], ["d", 1]]),
        ("empty is an error", []), ("zero frequency is an error", [["a", 0], ["b", 1]]),
        ("duplicate symbol is an error", [["a", 1], ["a", 2]]),
    ]
    hf_cases = []
    for name, freqs in hf:
        codes = _run(huffman_codes, freqs)
        hf_cases.append({"name": name, "frequencies": freqs, "codes": codes,
                         "total_bits": codes if codes == ERROR else huffman_total_bits(freqs, codes)})
    js = [
        ("classic", [["a", 2, 100], ["b", 1, 19], ["c", 2, 27], ["d", 1, 25], ["e", 3, 15]]),
        ("empty", []), ("single", [["x", 1, 5]]),
        ("all same deadline", [["a", 1, 10], ["b", 1, 30], ["c", 1, 20]]),
        ("profit ties keep input order", [["a", 2, 10], ["b", 2, 10], ["c", 2, 10]]),
        ("large deadline", [["a", 10, 1], ["b", 1, 2], ["c", 2, 3]]),
        ("latest free slot", [["a", 4, 20], ["b", 1, 10], ["c", 1, 40], ["d", 1, 30]]),
        ("zero profit job still scheduled", [["a", 1, 0], ["b", 2, 5]]),
        ("deadline zero is an error", [["a", 0, 5]]), ("negative profit is an error", [["a", 1, -5]]),
    ]
    return {
        "activity_selection": [{"name": n, "activities": a, "expected": _run(activity_selection, a)} for n, a in acts],
        "fractional_knapsack": [{"name": n, "weights": w, "values": v, "capacity": c,
                                 "expected": _run(fractional_knapsack, w, v, c)} for n, w, v, c in fk],
        "huffman": hf_cases,
        "job_sequencing": [{"name": n, "jobs": j, "expected": _run(job_sequencing, j)} for n, j in js],
    }


# A puzzle with exactly one solution that naive row-major backtracking solves in about 2,000
# candidate checks (the famous Wikipedia puzzle needs ~38,000, too slow for a plain R loop).
SUDOKU_PUZZLE = [
    [0, 3, 4, 0, 0, 0, 0, 1, 2],
    [0, 0, 2, 0, 9, 0, 0, 0, 0],
    [1, 9, 0, 0, 0, 0, 0, 0, 0],
    [0, 5, 0, 7, 0, 0, 0, 0, 3],
    [0, 2, 6, 0, 0, 3, 0, 0, 0],
    [0, 1, 0, 0, 0, 4, 8, 5, 6],
    [0, 6, 0, 0, 0, 0, 0, 8, 0],
    [0, 0, 7, 4, 0, 0, 0, 3, 5],
    [0, 0, 0, 0, 0, 0, 1, 0, 0],
]


def sudoku_solution_count(grid, limit=2):
    """Number of solutions, stopping at ``limit`` (used to prove the fixture puzzle is unique)."""
    g = [list(r) for r in grid]
    empties = [(r, c) for r in range(9) for c in range(9) if g[r][c] == 0]
    found = 0

    def go(k):
        nonlocal found
        if found >= limit:
            return
        if k == len(empties):
            found += 1
            return
        r, c = empties[k]
        for v in range(1, 10):
            if _sudoku_ok(g, r, c, v):
                g[r][c] = v
                go(k + 1)
                g[r][c] = 0

    go(0)
    return found


def backtracking_cases():
    solved = sudoku_solve(SUDOKU_PUZZLE)
    one_blank = [list(r) for r in solved]
    one_blank[8][8] = 0
    # Unsolvable without any clash among the givens: cell (0,0) sees 1..8 in its row and a 9
    # in its column, so it has no candidate. It is the FIRST empty cell, so naive row-major
    # backtracking fails immediately (keeps the R suite fast).
    dead_cell = [[0] * 9 for _ in range(9)]
    dead_cell[0] = [0, 1, 2, 3, 4, 5, 6, 7, 8]
    dead_cell[4][0] = 9
    clash = [list(r) for r in SUDOKU_PUZZLE]
    clash[0][0] = 3  # a second 3 in row 0
    sudoku = [
        ("unique solution", SUDOKU_PUZZLE), ("already solved", solved), ("one blank", one_blank),
        ("unsolvable dead cell", dead_cell), ("clashing givens", clash),
        ("wrong shape", [row[:8] for row in SUDOKU_PUZZLE]), ("value out of range", [[10] + row[1:] for row in SUDOKU_PUZZLE]),
    ]
    nq = []
    for n in range(0, 9):
        case = {"n": n, "count": n_queens_count(n)}
        if n <= 6:
            case["solutions"] = n_queens_solutions(n)
        nq.append(case)
    nq.append({"n": -1, "count": ERROR, "solutions": ERROR})
    perms = [("empty", []), ("single", [1]), ("two", [1, 2]), ("three sorted", [1, 2, 3]),
             ("input order not value order", [3, 1, 2]), ("duplicates are kept", [1, 1, 2]),
             ("four", [1, 2, 3, 4])]
    subs = [("empty", []), ("single", [7]), ("three", [1, 2, 3]), ("input order kept", [3, 1, 2]),
            ("duplicates are kept", [2, 2]), ("four", [1, 2, 3, 4])]
    mazes = [
        ("classic 4x4", [[1, 0, 0, 0], [1, 1, 0, 1], [1, 1, 0, 0], [0, 1, 1, 1]]),
        ("open 3x3", [[1, 1, 1], [1, 1, 1], [1, 1, 1]]),
        ("blocked start", [[0, 1], [1, 1]]), ("blocked end", [[1, 1], [1, 0]]),
        ("single open cell", [[1]]), ("single blocked cell", [[0]]),
        ("no route", [[1, 1, 0], [0, 0, 1], [1, 1, 1]]),
        ("rectangle needs U and L", [[1, 1, 1, 1], [0, 0, 0, 1], [1, 1, 1, 1], [1, 0, 0, 0], [1, 1, 1, 1]]),
        ("empty grid is an error", []), ("ragged grid is an error", [[1, 1], [1]]),
        ("bad value is an error", [[1, 2], [1, 1]]),
    ]
    return {
        "n_queens": nq,
        "sudoku": [{"name": n, "grid": g, "expected": _run(sudoku_solve, g)} for n, g in sudoku],
        "permutations": [{"name": n, "items": a, "expected": permutations(a)} for n, a in perms],
        "subsets": [{"name": n, "items": a, "expected": subsets(a)} for n, a in subs],
        "rat_in_maze": [{"name": n, "grid": g, "expected": _run(rat_in_maze, g)} for n, g in mazes],
    }


def divide_and_conquer_cases():
    rng = random.Random(20261216)
    inv = [("empty", []), ("single", [1]), ("sorted", [1, 2, 3, 4, 5]), ("reversed", [5, 4, 3, 2, 1]),
           ("classic", [2, 4, 1, 3, 5]), ("equal values are not inversions", [2, 2, 2, 2]),
           ("duplicates", [3, 1, 2, 3, 1]), ("negatives", [0, -1, 5, -10, 3, -1]),
           ("larger", [rng.randint(-50, 50) for _ in range(40)])]
    qs = [("classic k=2", [3, 2, 1, 5, 6, 4], 2), ("duplicates", [3, 2, 3, 1, 2, 4, 5, 5, 6], 4),
          ("minimum", [9, -3, 7, 0], 1), ("maximum", [9, -3, 7, 0], 4), ("single", [42], 1),
          ("all equal", [5, 5, 5], 2), ("sorted input", list(range(1, 21)), 13),
          ("reverse sorted input", list(range(20, 0, -1)), 7),
          ("k zero is an error", [1, 2, 3], 0), ("k too large is an error", [1, 2, 3], 4),
          ("empty is an error", [], 1)]
    pts_random = [[rng.randint(-1000, 1000), rng.randint(-1000, 1000)] for _ in range(60)]
    cp = [("two points", [[0, 0], [3, 4]]), ("classic", [[2, 3], [12, 30], [40, 50], [5, 1], [12, 10], [3, 4]]),
          ("duplicate points", [[1, 1], [5, 5], [1, 1]]), ("collinear vertical", [[0, 0], [0, 10], [0, 3], [0, 7]]),
          ("negatives", [[-5, -5], [-1, -2], [4, 4], [-2, -6]]),
          ("pair straddles the split", [[0, 0], [1, 100], [2, 0], [3, 100], [4, 0], [5, 50], [5, 51]]),
          ("random 60", pts_random), ("one point is an error", [[1, 2]]), ("empty is an error", [])]
    st = [("1x1", [[3]], [[-4]]), ("2x2", [[1, 2], [3, 4]], [[5, 6], [7, 8]]),
          ("3x3 padded to 4", [[1, 2, 3], [4, 5, 6], [7, 8, 9]], [[9, 8, 7], [6, 5, 4], [3, 2, 1]]),
          ("rectangular 2x3 times 3x2", [[1, 0, 2], [-1, 3, 1]], [[3, 1], [2, 1], [1, 0]]),
          ("row times column", [[1, 2, 3, 4, 5]], [[1], [1], [1], [1], [1]]),
          ("column times row", [[1], [2], [3]], [[4, 5, 6]]),
          ("identity 4x4", [[1 if i == j else 0 for j in range(4)] for i in range(4)],
           [[i * 4 + j for j in range(4)] for i in range(4)]),
          ("5x5 negatives", [[rng.randint(-9, 9) for _ in range(5)] for _ in range(5)],
           [[rng.randint(-9, 9) for _ in range(5)] for _ in range(5)]),
          ("inner dimension mismatch is an error", [[1, 2]], [[1, 2]]),
          ("empty is an error", [], [[1]]), ("ragged is an error", [[1, 2], [3]], [[1], [2]])]
    return {
        "inversions": [{"name": n, "array": a, **merge_sort_count_inversions(a)} for n, a in inv],
        "quickselect": [{"name": n, "array": a, "k": k, "expected": _run(quickselect, a, k)} for n, a, k in qs],
        "closest_pair": [{"name": n, "points": p, "expected": _run(closest_pair, p)} for n, p in cp],
        "strassen": [{"name": n, "a": a, "b": b, "expected": _run(strassen, a, b)} for n, a, b in st],
    }


def sliding_window_cases():
    ms = [("classic", [2, 1, 5, 1, 3, 2], 3), ("k equals length", [1, 2, 3], 3), ("k one", [4, -1, 9, 2], 1),
          ("all negative", [-8, -3, -6, -2, -5, -4], 2), ("mixed", [1, 4, 2, 10, 23, 3, 1, 0, 20], 4),
          ("k zero is an error", [1, 2], 0), ("k too large is an error", [1, 2], 3), ("empty is an error", [], 1)]
    ls = ["abcabcbb", "bbbbb", "pwwkew", "", "a", "dvdf", "abba", "tmmzuxt", "abcdef", "aab", " ", "Aa"]
    mw = [("ADOBECODEBANC", "ABC"), ("a", "a"), ("a", "aa"), ("aa", "aa"), ("", "a"), ("abc", ""),
          ("ab", "b"), ("bba", "ab"), ("cabwefgewcwaefgcf", "cae"), ("abcabc", "cba"), ("aAbB", "ab")]
    return {
        "max_sum_subarray": [{"name": n, "array": a, "k": k, "expected": _run(max_sum_subarray, a, k)}
                             for n, a, k in ms],
        "longest_substring_without_repeats": [
            {"text": s, "length": len(longest_substring_without_repeats(s)),
             "substring": longest_substring_without_repeats(s)} for s in ls],
        "minimum_window_substring": [{"s": s, "t": t, "expected": minimum_window_substring(s, t)} for s, t in mw],
    }


def _rabin_karp_collision():
    """Two different 6-letter strings with the same hash: deterministic birthday search."""
    rng, seen = random.Random(7), {}
    while True:
        w = "".join(rng.choice("abcdefghijklmnopqrstuvwxyz") for _ in range(6))
        h = rabin_karp_hash(w)
        if h in seen and seen[h] != w:
            return seen[h], w
        seen[h] = w


def string_matching_cases():
    c1, c2 = _rabin_karp_collision()
    search = [
        ("classic", "ABABDABACDABABCABAB", "ABABCABAB"), ("overlapping", "aaaaa", "aa"),
        ("several", "abracadabra", "abra"), ("no match", "hello", "xyz"),
        ("pattern longer than text", "ab", "abc"), ("whole text", "same", "same"),
        ("empty text", "", "a"), ("single char", "banana", "a"),
        ("self-overlapping pattern", "aabaabaaab", "aabaa"), ("case sensitive", "Aa aA", "a"),
        ("hash collision must be verified", c1 + c2 + c1, c2),
        ("empty pattern is an error", "abc", ""),
    ]
    prefix = ["", "a", "aaaa", "abab", "ababaca", "aabaaab", "abcd", "abacabab"]
    hashes = ["", "a", "ab", "abc", "hello world", c1, c2]
    z = ["", "a", "aaaaa", "aabxaab", "abacaba", "abcde", "aabcaabxaaaz"]
    man = ["", "a", "babad", "cbbd", "forgeeksskeegfor", "abacdfgdcaba", "aaaa", "abcde", "abaxyzzyxf", "Aa"]
    return {
        "search": [{"name": n, "text": t, "pattern": p, "expected": _run(naive_search, t, p)} for n, t, p in search],
        "prefix_function": [{"pattern": p, "expected": prefix_function(p)} for p in prefix],
        "rabin_karp_hash": [{"text": s, "expected": rabin_karp_hash(s)} for s in hashes],
        "z_array": [{"text": s, "expected": z_array(s)} for s in z],
        "manacher": [{"text": s, "expected": manacher(s)} for s in man],
    }


def bit_cases():
    return {
        "count_set_bits": [{"n": n, "expected": _run(count_set_bits, n)}
                           for n in [0, 1, 2, 3, 7, 8, 255, 1023, 1 << 30, INT31 - 1, 0b1010101010, -1, INT31]],
        "is_power_of_two": [{"n": n, "expected": is_power_of_two(n)}
                            for n in [0, 1, 2, 3, 4, 6, 16, 1024, 1 << 30, INT31 - 1, -1, -2, -INT31]],
        "single_number": [{"array": a, "expected": _run(single_number, a)}
                          for a in [[2, 2, 1], [4, 1, 2, 1, 2], [1], [-3, 5, 5], [0, 7, 7], [-1, -1, -2147483647],
                                    [9, 3, 9, 4, 3, 4, 6], []]],
        "bitmask_subsets": [{"items": a, "expected": _run(bitmask_subsets, a)}
                            for a in [[], [5], [1, 2, 3], [3, 1, 2], [2, 2], list(range(21))]],
    }


def math_cases():
    pairs = [(12, 18), (18, 12), (0, 0), (0, 5), (7, 0), (-12, 18), (12, -18), (-4, -6), (17, 13), (1, 1),
             (100, 10), (123456, 789012), (2 ** 20, 2 ** 15)]
    fp = [(2, 10, 1000), (2, 0, 7), (0, 0, 7), (0, 5, 7), (5, 3, 1), (3, 200, 13), (-2, 3, 5), (-7, 2, 10),
          (123456789, 987654321, 1_000_003), (2, 62, 94_906_265), (10, 18, 1_000_003),
          (2, -1, 5), (2, 3, 0), (2, 3, 94_906_266)]
    mi = [(3, 11), (10, 17), (1, 2), (-3, 11), (14, 11), (7, 1_000_003), (2, 4), (6, 9), (0, 5), (5, 1), (5, 0),
          (1, 7)]
    return {
        "gcd_lcm": [{"a": a, "b": b, "gcd": gcd(a, b), "lcm": lcm(a, b)} for a, b in pairs],
        "sieve": [{"n": n, "expected": sieve(n)} for n in [-5, 0, 1, 2, 3, 10, 30, 97, 100]],
        "fast_power": [{"base": b, "exp": e, "mod": m, "expected": _run(fast_power, b, e, m)} for b, e, m in fp],
        "mod_inverse": [{"a": a, "m": m, "expected": _run(mod_inverse, a, m)} for a, m in mi],
    }


# ==========================================================================
# Self-checks against brute force (cheap; run on every generation)
# ==========================================================================
def _self_check():
    rng = random.Random(1)
    for _ in range(200):
        a = [rng.randint(-5, 5) for _ in range(rng.randint(0, 8))]
        # LIS: brute force over index subsets, lexicographically smallest index tuple of max length.
        best = ()
        for r in range(len(a), 0, -1):
            cands = [c for c in itertools.combinations(range(len(a)), r)
                     if all(a[c[i]] < a[c[i + 1]] for i in range(len(c) - 1))]
            if cands:
                best = min(cands)
                break
        assert lis_length(a) == len(best) and lis_sequence(a) == [a[i] for i in best], a
        # three_sum
        brute = sorted({tuple(sorted(c)) for c in itertools.combinations(a, 3) if sum(c) == 1})
        assert three_sum(a, 1) == [list(t) for t in brute], a
        # inversions, quickselect
        inv = sum(1 for i in range(len(a)) for j in range(i + 1, len(a)) if a[i] > a[j])
        assert merge_sort_count_inversions(a) == {"sorted": sorted(a), "inversions": inv}
        for k in range(1, len(a) + 1):
            assert quickselect(a, k) == sorted(a)[k - 1]
        # closest pair
        pts = [[rng.randint(-20, 20), rng.randint(-20, 20)] for _ in range(rng.randint(2, 12))]
        assert closest_pair(pts) == min((p[0] - q[0]) ** 2 + (p[1] - q[1]) ** 2
                                        for p, q in itertools.combinations(pts, 2))
        # string matching and palindromes
        s = "".join(rng.choice("ab") for _ in range(rng.randint(0, 12)))
        p = "".join(rng.choice("ab") for _ in range(rng.randint(1, 3)))
        assert naive_search(s, p) == kmp_search(s, p) == rabin_karp_search(s, p) == z_search(s, p)
        brute_pal = ""
        for i in range(len(s)):
            for j in range(i + 1, len(s) + 1):
                if s[i:j] == s[i:j][::-1] and j - i > len(brute_pal):
                    brute_pal = s[i:j]
        assert manacher(s) == brute_pal, s
        assert z_array(s) == [len(_common_prefix(s, s[i:])) for i in range(len(s))]
        # strassen
        r, k, c = rng.randint(1, 5), rng.randint(1, 5), rng.randint(1, 5)
        x = [[rng.randint(-9, 9) for _ in range(k)] for _ in range(r)]
        y = [[rng.randint(-9, 9) for _ in range(c)] for _ in range(k)]
        assert strassen(x, y) == naive_multiply(x, y)
        # mod inverse / fast power
        m = rng.randint(2, 50)
        b = rng.randint(-50, 50)
        assert fast_power(b, k, m) == pow(b, k, m)
        if gcd(b, m) == 1:
            assert b * mod_inverse(b, m) % m == 1
    # Huffman: prefix-free and optimal total for the CLRS example (224 bits).
    freqs = [["a", 45], ["b", 13], ["c", 12], ["d", 16], ["e", 9], ["f", 5]]
    codes = [c for _, c in huffman_codes(freqs)]
    assert not any(x != y and y.startswith(x) for x in codes for y in codes)
    assert huffman_total_bits(freqs, huffman_codes(freqs)) == 224
    # Job sequencing: greedy profit equals brute-force optimum on the classic example.
    jobs = [["a", 2, 100], ["b", 1, 19], ["c", 2, 27], ["d", 1, 25], ["e", 3, 15]]
    assert job_sequencing(jobs)["profit"] == 142
    assert sudoku_solve(SUDOKU_PUZZLE)[0] == [5, 3, 4, 6, 7, 8, 9, 1, 2]
    assert sudoku_solution_count(SUDOKU_PUZZLE) == 1


def _common_prefix(a, b):
    """Common prefix of two strings (helper for the Z-array self-check)."""
    n = 0
    while n < len(a) and n < len(b) and a[n] == b[n]:
        n += 1
    return a[:n]


# ==========================================================================
# Entry point used by tools/generate_fixtures.py
# ==========================================================================
def _add_keys(files, path, new):
    payload = files.setdefault(path, {})
    for key, value in new.items():
        if key in payload:
            raise SystemExit(f"algorithms_more: {path} already has key {key!r}")
        payload[key] = value


def extend(files: dict[str, dict]) -> None:
    """Add this module's fixtures: new keys in two existing files, seven new category files."""
    _self_check()
    _add_keys(files, "algorithms/dynamicprogramming.json", dp_new_keys())
    _add_keys(files, "algorithms/twopointers.json", {"three_sum": three_sum_cases()})
    new_files = {
        "algorithms/greedy.json": greedy_cases(),
        "algorithms/backtracking.json": backtracking_cases(),
        "algorithms/divideandconquer.json": divide_and_conquer_cases(),
        "algorithms/slidingwindow.json": sliding_window_cases(),
        "algorithms/stringmatching.json": string_matching_cases(),
        "algorithms/bitmanipulation.json": bit_cases(),
        "algorithms/math.json": math_cases(),
    }
    for path, payload in new_files.items():
        if path in files:
            raise SystemExit(f"algorithms_more: {path} already exists")
        files[path] = payload
