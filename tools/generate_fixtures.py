#!/usr/bin/env python3
"""Generate the shared regression fixtures used by every language.

Why this file exists
--------------------
Every language in this repo implements the same data structures, algorithms
and design patterns. The *regression* suites in all six languages read the
same JSON files, so a behaviour change in any one implementation shows up as
a failing test. This script is the single source of truth for those files:

* It holds small, deliberately boring **reference implementations** written
  for clarity, not speed.
* It feeds hand-picked inputs (edge cases, known past bugs) through them.
* It writes the results to ``dsa/fixtures/regression`` and
  ``designpatterns/fixtures/regression``.

How to add a regression case
----------------------------
1. Add the input to the relevant ``*_cases()`` function below.
2. Run ``python3 tools/generate_fixtures.py``.
3. Run the regression suite of every language (``make test-regression``).
   Any language that disagrees with the reference has a bug.

DSA fixtures live in two folders, ``dsa/fixtures/regression/datastructures``
and ``dsa/fixtures/regression/algorithms``. The reference implementations for
the larger DSA catalogue live in ``tools/reference/`` and are merged in by
``build_dsa()``.

Encoding rules shared by all fixtures
-------------------------------------
* ``null`` means "operation returns nothing" (a mutator such as push).
* ``"error"`` means "operation must fail" (exception, Err, error value...).
* Integers only: money is in cents, time is in milliseconds.

Author: Animesh Kumar Dubey
"""

from __future__ import annotations


import json
from collections import deque
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DSA_DIR = ROOT / "dsa" / "fixtures" / "regression"
DP_DIR = ROOT / "designpatterns" / "fixtures" / "regression"

ERROR = "error"


def write(directory: Path, name: str, payload: dict) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / f"{name}.json"
    path.write_text(json.dumps(payload, indent=2) + "\n")
    print(f"wrote {path.relative_to(ROOT)}")


def run_script(factory, ops):
    """Apply a list of ``[op, *args]`` to a fresh object and collect results."""
    obj = factory()
    out = []
    for op, *args in ops:
        try:
            out.append(getattr(obj, op)(*args))
        except (IndexError, KeyError, ValueError):
            out.append(ERROR)
    return out


# --------------------------------------------------------------------------
# Reference data structures
# --------------------------------------------------------------------------
class RefDynamicArray:
    """Growable array: capacity starts at 4 and doubles when full. Never shrinks."""

    def __init__(self):
        self.cap, self.items = 4, []

    def _grow(self):
        if len(self.items) == self.cap:
            self.cap *= 2

    def push(self, x):
        self._grow()
        self.items.append(x)

    def get(self, i):
        if not 0 <= i < len(self.items):
            raise IndexError
        return self.items[i]

    def set(self, i, x):
        if not 0 <= i < len(self.items):
            raise IndexError
        self.items[i] = x

    def insert(self, i, x):
        if not 0 <= i <= len(self.items):
            raise IndexError
        self._grow()
        self.items.insert(i, x)

    def remove(self, i):
        if not 0 <= i < len(self.items):
            raise IndexError
        return self.items.pop(i)

    def index_of(self, x):
        return self.items.index(x) if x in self.items else -1

    def size(self):
        return len(self.items)

    def capacity(self):
        return self.cap

    def to_list(self):
        return list(self.items)


class RefLinkedList:
    def __init__(self):
        self.items = []

    def push_front(self, x):
        self.items.insert(0, x)

    def push_back(self, x):
        self.items.append(x)

    def pop_front(self):
        if not self.items:
            raise IndexError
        return self.items.pop(0)

    def pop_back(self):
        if not self.items:
            raise IndexError
        return self.items.pop()

    def peek_front(self):
        if not self.items:
            raise IndexError
        return self.items[0]

    def find(self, x):
        return self.items.index(x) if x in self.items else -1

    def remove(self, x):
        if x in self.items:
            self.items.remove(x)
            return True
        return False

    def reverse(self):
        self.items.reverse()

    def size(self):
        return len(self.items)

    def to_list(self):
        return list(self.items)


class RefStack:
    def __init__(self):
        self.items = []

    def push(self, x):
        self.items.append(x)

    def pop(self):
        if not self.items:
            raise IndexError
        return self.items.pop()

    def peek(self):
        if not self.items:
            raise IndexError
        return self.items[-1]

    def size(self):
        return len(self.items)

    def is_empty(self):
        return not self.items


class RefQueue:
    def __init__(self):
        self.items = deque()

    def enqueue(self, x):
        self.items.append(x)

    def dequeue(self):
        if not self.items:
            raise IndexError
        return self.items.popleft()

    def peek(self):
        if not self.items:
            raise IndexError
        return self.items[0]

    def size(self):
        return len(self.items)

    def is_empty(self):
        return not self.items


class RefBST:
    """Unbalanced BST. Duplicates are rejected. Two-child delete uses the in-order successor."""

    def __init__(self):
        self.root = None  # node = [value, left, right]
        self.count = 0

    def insert(self, x):
        if self.root is None:
            self.root, self.count = [x, None, None], 1
            return True
        node = self.root
        while True:
            if x == node[0]:
                return False
            side = 1 if x < node[0] else 2
            if node[side] is None:
                node[side] = [x, None, None]
                self.count += 1
                return True
            node = node[side]

    def contains(self, x):
        node = self.root
        while node:
            if x == node[0]:
                return True
            node = node[1] if x < node[0] else node[2]
        return False

    def remove(self, x):
        def rec(node, x):
            if node is None:
                return None, False
            if x < node[0]:
                node[1], ok = rec(node[1], x)
                return node, ok
            if x > node[0]:
                node[2], ok = rec(node[2], x)
                return node, ok
            if node[1] is None:
                return node[2], True
            if node[2] is None:
                return node[1], True
            succ = node[2]
            while succ[1]:
                succ = succ[1]
            node[0] = succ[0]
            node[2], _ = rec(node[2], succ[0])
            return node, True

        self.root, ok = rec(self.root, x)
        if ok:
            self.count -= 1
        return ok

    def min(self):
        if not self.root:
            raise ValueError
        n = self.root
        while n[1]:
            n = n[1]
        return n[0]

    def max(self):
        if not self.root:
            raise ValueError
        n = self.root
        while n[2]:
            n = n[2]
        return n[0]

    def height(self):
        def h(n):
            return 0 if n is None else 1 + max(h(n[1]), h(n[2]))

        return h(self.root)

    def size(self):
        return self.count

    def inorder(self):
        out = []

        def walk(n):
            if n:
                walk(n[1]), out.append(n[0]), walk(n[2])

        walk(self.root)
        return out

    def preorder(self):
        out = []

        def walk(n):
            if n:
                out.append(n[0]), walk(n[1]), walk(n[2])

        walk(self.root)
        return out


def script_cases(factory, scripts):
    return {"cases": [{"name": n, "ops": ops, "expected": run_script(factory, ops)} for n, ops in scripts]}


def array_cases():
    return script_cases(RefDynamicArray, [
        ("empty array errors on access", [["size"], ["capacity"], ["get", 0], ["remove", 0], ["to_list"]]),
        ("grows from 4 to 8 to 16", [["push", i] for i in range(9)] + [["size"], ["capacity"], ["to_list"]]),
        ("insert at front, middle and end", [["push", 1], ["push", 3], ["insert", 0, 0], ["insert", 2, 2],
                                            ["insert", 4, 4], ["insert", 9, 9], ["to_list"], ["capacity"]]),
        ("set, get, remove and index_of", [["push", 10], ["push", 20], ["push", 30], ["set", 1, 25], ["get", 1],
                                          ["remove", 0], ["index_of", 30], ["index_of", 99], ["set", 5, 1],
                                          ["get", -1], ["to_list"], ["size"]]),
    ])


def linkedlist_cases():
    return script_cases(RefLinkedList, [
        ("empty list errors", [["size"], ["pop_front"], ["pop_back"], ["peek_front"], ["to_list"]]),
        ("push both ends", [["push_back", 2], ["push_front", 1], ["push_back", 3], ["to_list"], ["size"],
                            ["peek_front"]]),
        ("pop until empty keeps tail consistent", [["push_back", 1], ["push_back", 2], ["pop_back"], ["pop_back"],
                                                  ["push_back", 3], ["to_list"], ["pop_front"], ["size"]]),
        ("find, remove first occurrence, reverse", [["push_back", 5], ["push_back", 7], ["push_back", 5],
                                                    ["push_back", 9], ["find", 5], ["find", 9], ["find", 42],
                                                    ["remove", 5], ["remove", 42], ["to_list"], ["reverse"],
                                                    ["to_list"], ["remove", 9], ["push_back", 1], ["to_list"]]),
    ])


def stack_cases():
    return script_cases(RefStack, [
        ("empty stack", [["is_empty"], ["size"], ["pop"], ["peek"]]),
        ("LIFO order", [["push", 1], ["push", 2], ["push", 3], ["peek"], ["pop"], ["pop"], ["size"], ["is_empty"],
                        ["pop"], ["is_empty"], ["pop"]]),
        ("many pushes", [["push", i] for i in range(20)] + [["size"], ["pop"], ["peek"]]),
    ])


def queue_cases():
    return script_cases(RefQueue, [
        ("empty queue", [["is_empty"], ["size"], ["dequeue"], ["peek"]]),
        ("FIFO order", [["enqueue", 1], ["enqueue", 2], ["enqueue", 3], ["peek"], ["dequeue"], ["dequeue"],
                        ["size"], ["dequeue"], ["is_empty"], ["dequeue"]]),
        # Past bug class: a circular buffer that wraps and then grows must keep order.
        ("wrap around then grow", [["enqueue", 1], ["enqueue", 2], ["enqueue", 3], ["dequeue"], ["dequeue"],
                                   ["enqueue", 4], ["enqueue", 5], ["enqueue", 6], ["enqueue", 7], ["enqueue", 8],
                                   ["size"], ["dequeue"], ["dequeue"], ["dequeue"], ["dequeue"], ["dequeue"],
                                   ["dequeue"], ["is_empty"]]),
    ])


def bst_cases():
    build = [["insert", x] for x in [50, 30, 70, 20, 40, 60, 80, 65]]
    return script_cases(RefBST, [
        ("empty tree", [["size"], ["height"], ["min"], ["max"], ["inorder"], ["contains", 1], ["remove", 1]]),
        ("insert and traverse", build + [["insert", 40], ["size"], ["height"], ["inorder"], ["preorder"],
                                         ["min"], ["max"], ["contains", 65], ["contains", 66]]),
        ("remove leaf, one child and two children", build + [["remove", 20], ["remove", 60], ["preorder"],
                                                             ["remove", 50], ["preorder"], ["remove", 50],
                                                             ["inorder"], ["size"], ["height"]]),
        ("sorted inserts make a linked list", [["insert", x] for x in range(1, 7)] + [["height"], ["preorder"]]),
    ])


# --------------------------------------------------------------------------
# Reference algorithms
# --------------------------------------------------------------------------
def sorting_cases():
    inputs = {
        "empty": [], "single": [7], "already sorted": [1, 2, 3, 4, 5], "reverse sorted": [5, 4, 3, 2, 1],
        "duplicates": [3, 1, 3, 2, 1, 3], "negatives": [0, -5, 12, -1, 7, -5], "all equal": [4, 4, 4, 4],
        "mixed larger": [29, -3, 14, 0, 88, 14, -27, 5, 61, 2, 2, 100, -100, 37],
    }
    return {"cases": [{"name": n, "input": v, "expected": sorted(v)} for n, v in inputs.items()]}


def binary_search(a, t):
    lo = lower_bound(a, t)
    return lo if lo < len(a) and a[lo] == t else -1


def lower_bound(a, t):
    lo, hi = 0, len(a)
    while lo < hi:
        mid = (lo + hi) // 2
        if a[mid] < t:
            lo = mid + 1
        else:
            hi = mid
    return lo


def searching_cases():
    data = [
        ("empty", [], 3), ("single hit", [3], 3), ("single miss", [3], 4),
        ("first element", [1, 3, 5, 7, 9], 1), ("last element", [1, 3, 5, 7, 9], 9),
        ("missing middle", [1, 3, 5, 7, 9], 6), ("below range", [1, 3, 5], -10), ("above range", [1, 3, 5], 10),
        ("leftmost duplicate", [1, 2, 2, 2, 3], 2), ("negatives", [-9, -4, -4, 0, 8], -4),
    ]
    return {"cases": [{"name": n, "array": a, "target": t, "binary_search": binary_search(a, t),
                       "lower_bound": lower_bound(a, t)} for n, a, t in data]}


def adjacency(n, edges, directed):
    adj = [[] for _ in range(n)]
    for e in edges:
        u, v = e[0], e[1]
        w = e[2] if len(e) > 2 else 1
        adj[u].append((v, w))
        if not directed:
            adj[v].append((u, w))
    return adj


def bfs(adj, s):
    seen, order, q = {s}, [], deque([s])
    while q:
        u = q.popleft()
        order.append(u)
        for v, _ in adj[u]:
            if v not in seen:
                seen.add(v)
                q.append(v)
    return order


def dfs(adj, s):
    seen, order = set(), []

    def visit(u):
        seen.add(u)
        order.append(u)
        for v, _ in adj[u]:
            if v not in seen:
                visit(v)

    visit(s)
    return order


def dijkstra(adj, s):
    # Simple O(V^2) version so the reference is easy to audit.
    n = len(adj)
    dist, done = [None] * n, [False] * n
    dist[s] = 0
    for _ in range(n):
        u = min((i for i in range(n) if not done[i] and dist[i] is not None), key=lambda i: dist[i], default=None)
        if u is None:
            break
        done[u] = True
        for v, w in adj[u]:
            if dist[v] is None or dist[u] + w < dist[v]:
                dist[v] = dist[u] + w
    return [-1 if d is None else d for d in dist]


def kahn(n, edges):
    adj = adjacency(n, edges, True)
    indeg = [0] * n
    for u in range(n):
        for v, _ in adj[u]:
            indeg[v] += 1
    q = deque(i for i in range(n) if indeg[i] == 0)
    order = []
    while q:
        u = q.popleft()
        order.append(u)
        for v, _ in adj[u]:
            indeg[v] -= 1
            if indeg[v] == 0:
                q.append(v)
    return order if len(order) == n else []


def graph_cases():
    traversal = [
        ("undirected tree", 6, False, [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]], 0),
        ("undirected cycle", 5, False, [[0, 1], [1, 2], [2, 3], [3, 4], [4, 0]], 0),
        ("directed with unreachable", 6, True, [[0, 2], [0, 1], [2, 3], [1, 3], [3, 4]], 0),
        ("start in the middle", 5, False, [[0, 1], [1, 2], [2, 3], [3, 4]], 2),
        ("isolated vertex", 3, False, [[0, 1]], 2),
    ]
    shortest = [
        ("classic weighted", 5, True, [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1], [2, 3, 5], [3, 4, 3]], 0),
        ("undirected with unreachable", 5, False, [[0, 1, 7], [1, 2, 1], [0, 2, 9]], 0),
        ("zero weights", 4, True, [[0, 1, 0], [1, 2, 0], [0, 2, 5], [2, 3, 1]], 0),
    ]
    topo = [
        ("course schedule", 6, [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]),
        ("chain", 4, [[0, 1], [1, 2], [2, 3]]),
        ("cycle returns empty", 3, [[0, 1], [1, 2], [2, 0]]),
        ("no edges", 3, []),
    ]
    return {
        "traversal": [{"name": n, "n": k, "directed": d, "edges": e, "source": s,
                       "bfs": bfs(adjacency(k, e, d), s), "dfs": dfs(adjacency(k, e, d), s)}
                      for n, k, d, e, s in traversal],
        "shortest_path": [{"name": n, "n": k, "directed": d, "edges": e, "source": s,
                           "distances": dijkstra(adjacency(k, e, d), s)} for n, k, d, e, s in shortest],
        "topological": [{"name": n, "n": k, "edges": e, "order": kahn(k, e)} for n, k, e in topo],
    }


def fib(n):
    a, b = 0, 1
    for _ in range(n):
        a, b = b, a + b
    return a


def coin_change(coins, amount):
    inf = amount + 1
    dp = [0] + [inf] * amount
    for x in range(1, amount + 1):
        for c in coins:
            if c <= x:
                dp[x] = min(dp[x], dp[x - c] + 1)
    return -1 if dp[amount] > amount else dp[amount]


def lcs(a, b):
    dp = [[0] * (len(b) + 1) for _ in range(len(a) + 1)]
    for i in range(1, len(a) + 1):
        for j in range(1, len(b) + 1):
            dp[i][j] = dp[i - 1][j - 1] + 1 if a[i - 1] == b[j - 1] else max(dp[i - 1][j], dp[i][j - 1])
    return dp[len(a)][len(b)]


def knapsack(weights, values, cap):
    dp = [0] * (cap + 1)
    for w, v in zip(weights, values):
        for c in range(cap, w - 1, -1):
            dp[c] = max(dp[c], dp[c - w] + v)
    return dp[cap]


def dp_cases():
    return {
        "fibonacci": [{"n": n, "expected": fib(n)} for n in [0, 1, 2, 10, 30, 50, 70]],
        "coin_change": [{"coins": c, "amount": a, "expected": coin_change(c, a)} for c, a in [
            ([1, 2, 5], 11), ([2], 3), ([1], 0), ([1, 3, 4], 6), ([186, 419, 83, 408], 6249), ([5, 10], 1)]],
        "lcs": [{"a": a, "b": b, "expected": lcs(a, b)} for a, b in [
            ("abcde", "ace"), ("abc", "def"), ("", "abc"), ("AGGTAB", "GXTXAYB"), ("same", "same")]],
        "knapsack": [{"weights": w, "values": v, "capacity": c, "expected": knapsack(w, v, c)} for w, v, c in [
            ([1, 3, 4, 5], [1, 4, 5, 7], 7), ([10, 20, 30], [60, 100, 120], 50), ([5], [10], 4), ([], [], 10),
            ([2, 2, 2], [3, 3, 3], 6),
            # Past bug: a 32-bit table wrapped these totals and answered with a smaller one.
            ([1, 1], [2_000_000_000, 2_000_000_000], 2), ([1, 2, 3], [2_147_483_647] * 3, 6)]],
    }


def pair_sum(a, t):
    i, j = 0, len(a) - 1
    while i < j:
        s = a[i] + a[j]
        if s == t:
            return [i, j]
        if s < t:
            i += 1
        else:
            j -= 1
    return []


def is_palindrome(text):
    chars = [c.lower() for c in text if c.isascii() and c.isalnum()]
    return chars == chars[::-1]


def max_area(h):
    i, j, best = 0, len(h) - 1, 0
    while i < j:
        best = max(best, (j - i) * min(h[i], h[j]))
        if h[i] < h[j]:
            i += 1
        else:
            j -= 1
    return best


def two_pointer_cases():
    return {
        "pair_sum": [{"array": a, "target": t, "expected": pair_sum(a, t)} for a, t in [
            ([1, 2, 4, 7, 11, 15], 15), ([1, 2, 3], 7), ([], 0), ([-3, -1, 0, 2, 5], -1), ([2, 2, 3, 3], 6)]],
        "remove_duplicates": [{"array": a, "expected": sorted(set(a))} for a in [
            [1, 1, 2], [], [0, 0, 1, 1, 1, 2, 2, 3, 3, 4], [5], [-1, -1, -1]]],
        "is_palindrome": [{"text": t, "expected": is_palindrome(t)} for t in [
            "A man, a plan, a canal: Panama", "race a car", "", " ", "No 'x' in Nixon", "ab"]],
        "max_area": [{"heights": h, "expected": max_area(h)} for h in [
            [1, 8, 6, 2, 5, 4, 8, 3, 7], [1, 1], [4, 3, 2, 1, 4], [1, 2, 1], [2]]],
    }


# --------------------------------------------------------------------------
# Reference design patterns
# --------------------------------------------------------------------------
MENU = {"espresso": 200, "house_blend": 150}
ADDONS = {"milk": 50, "sugar": 20, "whip": 70}
NAMES = {"espresso": "Espresso", "house_blend": "House Blend", "milk": "Milk", "sugar": "Sugar", "whip": "Whip"}


def decorator_cases():
    combos = [("espresso", []), ("espresso", ["milk"]), ("house_blend", ["milk", "sugar", "whip"]),
              ("espresso", ["whip", "whip"]), ("house_blend", ["sugar", "milk"])]
    return {
        "menu": {"bases": MENU, "addons": ADDONS, "names": NAMES},
        "cases": [{"base": b, "addons": a, "expected_cost": MENU[b] + sum(ADDONS[x] for x in a),
                   "expected_description": ", ".join([NAMES[b]] + [NAMES[x] for x in a])} for b, a in combos],
    }


def price(strategy, params, unit_cents, qty):
    base = unit_cents * qty
    if strategy == "regular":
        return base
    if strategy == "percentage":
        # integer maths: round half up to the nearest cent
        return (base * (100 - params["percent"]) + 50) // 100
    if strategy == "bulk":
        if qty >= params["threshold"]:
            return (unit_cents - params["discount_cents"]) * qty
        return base
    raise ValueError(strategy)


def strategy_cases():
    data = [("regular", {}, 1999, 3), ("percentage", {"percent": 10}, 1999, 3), ("percentage", {"percent": 0}, 500, 1),
            ("percentage", {"percent": 15}, 333, 1), ("bulk", {"threshold": 10, "discount_cents": 100}, 1000, 9),
            ("bulk", {"threshold": 10, "discount_cents": 100}, 1000, 10), ("regular", {}, 0, 5)]
    return {"cases": [{"strategy": s, "params": p, "unit_price_cents": u, "quantity": q,
                       "expected_cents": price(s, p, u, q)} for s, p, u, q in data]}


def observer_cases():
    def run(ops):
        subs, out = {}, []
        for op in ops:
            if op[0] == "subscribe":
                lst = subs.setdefault(op[2], [])
                if op[1] not in lst:
                    lst.append(op[1])
            elif op[0] == "unsubscribe":
                if op[1] in subs.get(op[2], []):
                    subs[op[2]].remove(op[1])
            elif op[0] == "publish":
                out.extend(f"{s}:{op[2]}" for s in subs.get(op[1], []))
        return out

    scripts = [
        ("delivery follows subscription order", [["subscribe", "billing", "order.created"],
                                                 ["subscribe", "email", "order.created"],
                                                 ["publish", "order.created", "o1"]]),
        ("unsubscribe stops delivery", [["subscribe", "a", "t"], ["subscribe", "b", "t"], ["publish", "t", "m1"],
                                        ["unsubscribe", "a", "t"], ["publish", "t", "m2"]]),
        ("topics are isolated", [["subscribe", "a", "x"], ["subscribe", "b", "y"], ["publish", "y", "m"],
                                 ["publish", "z", "nobody"]]),
        ("duplicate subscribe is ignored", [["subscribe", "a", "t"], ["subscribe", "a", "t"], ["publish", "t", "once"],
                                           ["unsubscribe", "ghost", "t"], ["publish", "t", "twice"]]),
    ]
    return {"cases": [{"name": n, "ops": o, "expected": run(o)} for n, o in scripts]}


def command_cases():
    def run(ops):
        text, undo, redo, out = "", [], [], []
        for op in ops:
            if op[0] == "append":
                undo.append(text)
                text += op[1]
                redo.clear()
            elif op[0] == "delete":
                undo.append(text)
                text = text[:max(0, len(text) - op[1])]
                redo.clear()
            elif op[0] == "undo" and undo:
                redo.append(text)
                text = undo.pop()
            elif op[0] == "redo" and redo:
                undo.append(text)
                text = redo.pop()
            out.append(text)
        return out

    scripts = [
        ("append and undo", [["append", "Hello"], ["append", " World"], ["undo"], ["undo"], ["undo"]]),
        ("redo after undo", [["append", "ab"], ["append", "cd"], ["undo"], ["redo"], ["redo"]]),
        ("new command clears redo", [["append", "x"], ["undo"], ["append", "y"], ["redo"], ["undo"], ["redo"]]),
        ("delete more than length", [["append", "abc"], ["delete", 2], ["delete", 10], ["undo"], ["undo"]]),
    ]
    return {"cases": [{"name": n, "ops": o, "expected": run(o)} for n, o in scripts]}


TRANSITIONS = {
    ("NEW", "pay"): "PAID", ("NEW", "cancel"): "CANCELLED",
    ("PAID", "ship"): "SHIPPED", ("PAID", "cancel"): "CANCELLED",
    ("SHIPPED", "deliver"): "DELIVERED",
}


def state_cases():
    def run(events):
        state, out = "NEW", []
        for e in events:
            nxt = TRANSITIONS.get((state, e))
            if nxt is None:
                out.append(ERROR)
            else:
                state = nxt
                out.append(state)
        return out

    scripts = [("happy path", ["pay", "ship", "deliver"]), ("cancel before payment", ["cancel", "pay"]),
               ("cannot ship unpaid", ["ship", "pay", "ship"]), ("cannot cancel after shipping", ["pay", "ship", "cancel", "deliver"]),
               ("terminal state rejects everything", ["pay", "ship", "deliver", "pay", "cancel"])]
    return {"initial_state": "NEW", "cases": [{"name": n, "events": e, "expected": run(e)} for n, e in scripts]}


def circuit_breaker_cases():
    def run(threshold, timeout, steps):
        state, failures, opened_at, out = "CLOSED", 0, 0, []
        for step in steps:
            t, outcome = step["t"], step["outcome"]
            if state == "OPEN":
                if t - opened_at >= timeout:
                    state = "HALF_OPEN"
                else:
                    out.append({"result": "rejected", "state": state})
                    continue
            if outcome == "success":
                failures, state = 0, "CLOSED"
                out.append({"result": "ok", "state": state})
            else:
                if state == "HALF_OPEN":
                    state, opened_at = "OPEN", t
                else:
                    failures += 1
                    if failures >= threshold:
                        state, opened_at = "OPEN", t
                out.append({"result": "error", "state": state})
        return out

    def steps(*pairs):
        return [{"t": t, "outcome": o} for t, o in pairs]

    scripts = [
        ("trips after threshold", 3, 1000, steps((0, "failure"), (10, "failure"), (20, "failure"), (30, "success"))),
        ("success resets failure count", 3, 1000, steps((0, "failure"), (1, "failure"), (2, "success"),
                                                        (3, "failure"), (4, "failure"), (5, "success"))),
        ("half open trial succeeds", 2, 100, steps((0, "failure"), (1, "failure"), (50, "success"),
                                                  (101, "success"), (102, "failure"))),
        ("half open trial fails and reopens", 1, 100, steps((0, "failure"), (100, "failure"), (150, "success"),
                                                           (200, "success"))),
    ]
    return {"cases": [{"name": n, "failure_threshold": th, "reset_timeout_ms": to, "steps": st,
                       "expected": run(th, to, st)} for n, th, to, st in scripts]}


def retry_cases():
    def run(cfg, outcomes):
        delays, attempts = [], 0
        for i in range(cfg["max_attempts"]):
            attempts += 1
            ok = i < len(outcomes) and outcomes[i] == "ok"
            if ok:
                return {"result": "ok", "attempts": attempts, "delays_ms": delays}
            if attempts < cfg["max_attempts"]:
                delays.append(min(cfg["base_delay_ms"] * cfg["multiplier"] ** i, cfg["max_delay_ms"]))
        return {"result": "error", "attempts": attempts, "delays_ms": delays}

    cfg = {"max_attempts": 4, "base_delay_ms": 100, "multiplier": 2, "max_delay_ms": 300}
    scripts = [("first try succeeds", cfg, ["ok"]), ("succeeds on third attempt", cfg, ["fail", "fail", "ok"]),
               ("gives up after max attempts", cfg, ["fail", "fail", "fail", "fail"]),
               ("single attempt never sleeps", {**cfg, "max_attempts": 1}, ["fail"]),
               ("delay is capped", {"max_attempts": 6, "base_delay_ms": 50, "multiplier": 3, "max_delay_ms": 1000},
                ["fail"] * 5 + ["ok"])]
    return {"cases": [{"name": n, "config": c, "outcomes": o, "expected": run(c, o)} for n, c, o in scripts]}


def saga_cases():
    def run(steps):
        log, done = [], []
        for s in steps:
            if s["fail"]:
                log.append(f"fail:{s['name']}")
                log.extend(f"undo:{d}" for d in reversed(done))
                return {"status": "COMPENSATED", "log": log}
            log.append(f"do:{s['name']}")
            done.append(s["name"])
        return {"status": "COMPLETED", "log": log}

    def st(*names_fail):
        return [{"name": n, "fail": f} for n, f in names_fail]

    scripts = [("all steps succeed", st(("reserve_stock", False), ("charge_card", False), ("ship", False))),
               ("payment fails", st(("reserve_stock", False), ("charge_card", True), ("ship", False))),
               ("last step fails", st(("reserve_stock", False), ("charge_card", False), ("ship", True))),
               ("first step fails", st(("reserve_stock", True), ("charge_card", False)))]
    return {"cases": [{"name": n, "steps": s, "expected": run(s)} for n, s in scripts]}


def api_gateway_cases():
    routes = [["/users", "user-service"], ["/users/admin", "admin-service"], ["/orders", "order-service"], ["/", "web-frontend"]]

    def route(path, table):
        best, best_len = None, -1
        for prefix, svc in table:
            matches = (prefix == "/" or path == prefix or path.startswith(prefix + "/"))
            if matches and len(prefix) > best_len:
                best, best_len = svc, len(prefix)
        return best if best else "404"

    paths = ["/users", "/users/42", "/users/admin", "/users/admin/audit", "/usersx", "/orders/7/items", "/", "/about"]
    no_root = routes[:3]
    return {"cases": [
        {"name": "with catch-all root", "routes": routes, "requests": [{"path": p, "expected": route(p, routes)} for p in paths]},
        {"name": "without root route", "routes": no_root, "requests": [{"path": p, "expected": route(p, no_root)} for p in paths]},
    ]}


def build_dsa() -> dict:
    """All DSA fixtures, keyed by path relative to dsa/fixtures/regression."""
    files = {
        "datastructures/array.json": array_cases(),
        "datastructures/linkedlist.json": linkedlist_cases(),
        "datastructures/stack.json": stack_cases(),
        "datastructures/queue.json": queue_cases(),
        "datastructures/binarysearchtree.json": bst_cases(),
        "algorithms/sorting.json": sorting_cases(),
        "algorithms/searching.json": searching_cases(),
        "algorithms/graph.json": graph_cases(),
        "algorithms/dynamicprogramming.json": dp_cases(),
        "algorithms/twopointers.json": two_pointer_cases(),
    }
    # Extension modules in tools/reference/ add new files or new keys to the
    # payloads above. They never change an existing key, so older readers keep working.
    import importlib
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parent))
    for name in ("datastructures", "algorithms_core", "algorithms_more"):
        try:
            module = importlib.import_module(f"reference.{name}")
        except ModuleNotFoundError as exc:
            if exc.name not in (f"reference.{name}", "reference"):
                raise
            continue
        before = {k: dict(v) for k, v in files.items()}
        module.extend(files)
        for key, payload in before.items():
            for field, value in payload.items():
                if files[key].get(field) != value:
                    raise SystemExit(f"reference.{name} changed existing field {field!r} in {key}")
    # The first prototype kept every graph algorithm in one algorithms/graph.json.
    # Its cases now live (values unchanged) in graphtraversal.json, shortestpath.json
    # and graphordering.json, so the combined file is only an input and is not written.
    if "algorithms/graphtraversal.json" in files:
        files.pop("algorithms/graph.json")
    return files


def build_designpatterns() -> dict:
    """All design-pattern fixtures, keyed by file name (without .json) in designpatterns/fixtures/regression."""
    files = {
        "decorator": decorator_cases(), "strategy": strategy_cases(), "observer": observer_cases(),
        "command": command_cases(), "state": state_cases(), "circuitbreaker": circuit_breaker_cases(),
        "retry": retry_cases(), "saga": saga_cases(), "apigateway": api_gateway_cases(),
    }
    # Every tools/reference/designpatterns_<group>.py module adds the fixtures of
    # one group of patterns through extend(files). A module may only add new
    # files, never replace one, so groups stay independent of each other.
    import importlib
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parent))
    for path in sorted((Path(__file__).resolve().parent / "reference").glob("designpatterns_*.py")):
        module = importlib.import_module(f"reference.{path.stem}")
        before = set(files)
        snapshot = {k: json.dumps(v, sort_keys=True) for k, v in files.items()}
        module.extend(files)
        for key in before:
            if json.dumps(files[key], sort_keys=True) != snapshot[key]:
                raise SystemExit(f"reference.{path.stem} changed existing fixture {key!r}")
    return files


def main() -> None:
    for rel, payload in build_dsa().items():
        sub, name = rel.rsplit("/", 1)
        write(DSA_DIR / sub, name.removesuffix(".json"), payload)
    for name, payload in build_designpatterns().items():
        write(DP_DIR, name, payload)


if __name__ == "__main__":
    main()
