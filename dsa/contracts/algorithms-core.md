# Contract: `algorithms_core` (sorting, searching, graph traversal, shortest paths, MST, graph ordering)

Reference implementation: `tools/reference/algorithms_core.py` (merged into the fixtures by
`tools/generate_fixtures.py` → `build_dsa()`). When this document and the reference disagree, the
reference's fixture output wins; report the disagreement.

Fixtures (all under `dsa/fixtures/regression/`):

| file | keys added / created by this module |
|---|---|
| `algorithms/sorting.json` (existing) | existing `cases`; NEW `algorithms`, `extra_cases`, `wide_range_cases`, `wide_range_algorithms`, `stable_algorithms`, `stability_cases` |
| `algorithms/searching.json` (existing) | existing `cases`; NEW `linear_search`, `sorted_search_algorithms`, `sorted_search`, `search_rotated`, `ternary_search`, `integer_sqrt`, `ship_within_days`, `min_eating_speed` |
| `algorithms/graphtraversal.json` (NEW) | `traversal`, `cycle_detection`, `connected_components`, `bipartite` |
| `algorithms/shortestpath.json` (NEW) | `dijkstra`, `bellman_ford`, `floyd_warshall`, `astar` |
| `algorithms/minimumspanningtree.json` (NEW) | `mst` |
| `algorithms/graphordering.json` (NEW) | `topological`, `strongly_connected_components` |

The first prototype's combined `algorithms/graph.json` is retired; its cases were copied (values identical) into the new graph files.

## 0. Conventions that apply to every item

* **Names.** Function names below are snake_case; map them to the language's convention
  (`tim_sort` → `timSort` in Java/JS, `TimSort` in Go, `tim_sort` in Rust/Python/R).
* **Folders.** `dsa/<lang>/algorithms/<category>/<algorithm>/` exactly as in the catalogue.
  Graph support code (adjacency builder, validation, union-find used by Kruskal, normalisers) lives in
  `dsa/<lang>/algorithms/graphutil/`.
* **"error"** in a fixture means the call must fail in the language's idiomatic way (exception,
  `Err`, error value, `stop()`). Tests only check that it fails, not the message.
* **Integers.** Use 64-bit integers everywhere (Java `long`, Go `int`/`int64`, Rust `i64`, JS
  `number` is fine, R doubles are fine). Some fixtures deliberately exceed 32 bits (distances of
  3·10^9, `integer_sqrt(2^53 − 1)`, radix/bucket intermediate products).
* **null inside a result** (only Bellman-Ford distances and Floyd-Warshall matrices) means "no
  value / unreachable": Java `null` in a `List<Long>`/`Long[][]`, Python `None`, JS `null`, Go a
  pointer or `(value, ok)` pair converted for comparison, Rust `Option<i64>`, R `NA` (jsonlite turns
  `null` into `NA` when simplifying; compare with `identical()` after converting both sides).
* **Comparison** is exact equality of the JSON value unless the item says otherwise. No floats
  appear anywhere in this module.
* **Inputs are never mutated** by the sorts and searches (sorts return a new list; an additional
  in-place variant is allowed but the fixture is run against the copying one).

### Graph input format (graphtraversal, shortestpath, minimumspanningtree, graphordering)

* `n`: number of vertices, ids `0..n-1`. `n = 0` is valid (empty graph).
* `edges`: list of `[u, v]` or `[u, v, w]`; a missing weight means `w = 1`. Weights may be
  negative where the algorithm allows it. Self-loops (`u == v`) and parallel edges are allowed and
  kept (multigraph).
* `directed`: boolean, where the function takes it.
* **Adjacency order (the tie-break for every traversal):** `adj[u]` lists `(v, w)` pairs in edge
  insertion order; an undirected edge `[u, v]` is appended to `adj[u]` and then to `adj[v]` at the
  moment it is read, so an undirected self-loop `[u, u]` appears TWICE in `adj[u]`.
* **Validation:** `n < 0`, an edge endpoint outside `[0, n)`, or a `source` outside `[0, n)` →
  "error". Validate before doing any work. (Fixture key: the cases named "... out of range".)
* **Normalised groups** (connected components, SCCs): each group sorted ascending, then the list of
  groups sorted by its first (= smallest) element. `n = 0` gives `[]`.

---

## 1. Sorting — `algorithms/sorting/<folder>/`

Every sort: `xxx_sort(items: list[int]) -> list[int]`, returns a NEW list in ascending order.
Integers may be negative. No errors are defined (empty input returns `[]`).

### Fixture keys in `algorithms/sorting.json` (apply to ALL sorts unless stated)

| key | shape | who must pass it | compare |
|---|---|---|---|
| `cases` (existing) | `{name, input, expected}` | all 11 (`algorithms` lists them) | exact |
| `extra_cases` | `{name, input, expected}`; values in [−5000, 5000]; lengths up to 150 (timsort runs, duplicates, multi-digit radix, negatives) | all 11 | exact |
| `wide_range_cases` | `{name, input, expected}`; values in [−10^9, 10^9] | every name in `wide_range_algorithms` (= all except `counting_sort`, whose O(max−min) memory makes it unsuitable) | exact |
| `stability_cases` | `{name, records, expected}`; `records` = list of `[key:int, tag:string]` | every name in `stable_algorithms`: `bubble_sort, insertion_sort, merge_sort, counting_sort, radix_sort, tim_sort` | exact (whole records, in order) |

**Stability API (portable definition).** Each stable sort must be callable on `[key, tag]` records,
ordering by `key` ONLY (the tag is never compared). How a language exposes this is its choice: a
generic version with a key function / comparator (`merge_sort(items, key=...)`, `Comparator`,
`sort_by_key`), or a second function `xxx_sort_by_key(records)`. Counting and radix sort take an
integer key extractor. `expected` is the stable order (equal keys in input order). Tags inside each
equal-key group are deliberately in DESCENDING alphabetical order, so a sort that compares whole
records instead of keys fails. The other five sorts are not required to be stable and are not tested
for it (bucket sort as specified below happens to be stable too).

### Per algorithm

| folder | function | contract details | complexity (time / extra space) |
|---|---|---|---|
| `bubblesort` | `bubble_sort` | Passes over `a[0..end]`, swap adjacent when `a[i+1] < a[i]` (strict). Stop early after a pass with no swap. STABLE. | O(n²) worst/avg, O(n) best / O(1) |
| `selectionsort` | `selection_sort` | Find the minimum of the suffix (first occurrence on ties), swap to front. Not stable. | O(n²) always / O(1) |
| `insertionsort` (existing) | `insertion_sort` | Shift while strictly greater. STABLE. | O(n²) worst, O(n) best / O(1) |
| `mergesort` (existing) | `merge_sort` | Top-down; left half = first `n // 2`; merge takes LEFT on ties. STABLE. | O(n log n) / O(n) |
| `quicksort` (existing) | `quick_sort` | Median-of-three pivot + three-way partition; recurse into the smaller side, loop on the larger (O(log n) stack). Not stable. | O(n log n) expected, O(n²) worst / O(log n) |
| `heapsort` (existing) | `heap_sort` | Bottom-up max-heap build, then swap root to end and sift down. Not stable. | O(n log n) / O(1) |
| `countingsort` (existing) | `counting_sort` | Offset by `min`, counts, prefix sums, place walking the input RIGHT→LEFT (this is what makes it stable). STABLE. | O(n + k), k = max−min+1 / O(n + k) |
| `radixsort` | `radix_sort` | LSD, base 10. **Negatives:** shift every key by the minimum (`key − min ≥ 0`), take digits of the shifted value, move whole elements (so nothing needs un-shifting). Passes continue while `place ≤ max − min` (at least one pass). In JS and R, where `max − min` of two exact integers can pass 2^53, sort the negatives and the rest separately for such a span. Each pass is a stable distribution by digit. STABLE. Use 64-bit (`max − min` reaches 2·10^9). | O(d·(n + 10)), d = digits of max−min / O(n) |
| `bucketsort` | `bucket_sort` | `n = len(items)` buckets; bucket index `(key − min) * n // (max − min + 1)` (integer division, always in `[0, n−1]`; the product needs 64 bits); distribute in input order; insertion-sort each bucket; concatenate. Stable as a consequence. | O(n) expected for uniform data, O(n²) worst / O(n) |
| `shellsort` | `shell_sort` | Shell's gaps `n//2, n//4, …, 1`; gapped insertion sort. Not stable. (Other gap sequences give the same output and are allowed; document the one used.) | O(n²) worst with these gaps / O(1) |
| `timsort` | `tim_sort` | See below. STABLE. | O(n log n) worst, O(n) on sorted input / O(n) |

**Timsort (simplified, MIN_RUN = 32 fixed, no galloping).**
1. From the current position find a natural run: non-descending (`a[i] <= a[i+1]`) or STRICTLY
   descending (`a[i] > a[i+1]`); a strictly descending run is reversed in place. Never reverse a
   non-strict descending run (equal keys would swap).
2. If the run is shorter than `min(MIN_RUN, remaining)`, extend it to that length with binary
   insertion sort; the insertion point is the UPPER bound (after equal keys).
3. Push `(start, length)` on a run stack and merge adjacent runs (left run wins ties) while the
   invariants hold, using the corrected rule: with lengths `…, W, Z, Y, X` (X on top), merge if
   `Z <= Y + X` or `W <= Z + Y` (merge Y with the smaller of Z and X), else if `Y <= X` merge Y and X.
   At the end merge everything that remains (merging Y with the smaller neighbour).
Output does not depend on these merge-order details (any correct stable merge order gives the same
result), but fixtures with ≥ 64 elements exist so that the merge path is actually exercised.
Galloping is optional.

### Named bug ideas (sorting)
* `bucket_sort_maximum_lands_in_bucket_n`: dividing by `max − min` instead of `max − min + 1` →
  index out of range when the maximum is present (`extra_cases` "bucket: maximum appears twice").
* `radix_sort_negative_numbers`: digit extraction on negative keys (e.g. `-45 % 10` differs between
  languages) or forgetting the shift (`extra_cases` "radix with negatives", `stability_cases`
  "negative keys").
* `tim_sort_reverses_non_strict_descending_run`: breaks stability (`stability_cases` "descending pairs
  with ties"; `extra_cases` "timsort: reverse sorted with duplicates (70)").
* `counting_sort_forward_placement_unstable`: placing left→right with end positions reverses equal keys.
* `bubble_sort_no_early_exit` (performance, unit test: count passes on sorted input = 1).
* `merge_sort_takes_right_on_tie` breaks stability (`stability_cases` "equal keys keep input order").

---

## 2. Searching — `algorithms/searching/<folder>/`

All "sorted" searches take an ascending list of integers (duplicates allowed) and return the
**leftmost** index of `target`, or `-1`.

| folder | function(s) | inputs → output | errors | complexity |
|---|---|---|---|---|
| `linearsearch` (existing) | `linear_search(items, target)` | unsorted list → first index or −1 | none | O(n) / O(1) |
| `binarysearch` (existing) | `binary_search(items, target)` → leftmost or −1; `lower_bound(items, target)` → first `i` with `items[i] >= target` (`len` if none); `search_rotated(items, target)` | | none | O(log n) / O(1) |
| `jumpsearch` | `jump_search(items, target)` | leftmost or −1 | none | O(√n) / O(1) |
| `interpolationsearch` | `interpolation_search(items, target)` | leftmost or −1 | none | O(log log n) expected on uniform data, O(n) worst / O(1) |
| `exponentialsearch` | `exponential_search(items, target)` | leftmost or −1 | none | O(log i), i = answer position / O(1) |
| `ternarysearch` | `ternary_search(items)` | strictly unimodal list → index of the maximum | empty list → error | O(log n) / O(1) |
| `binarysearchonanswer` (existing `integer_sqrt` + 2 new) | `integer_sqrt(n)`, `ship_within_days(weights, days)`, `min_eating_speed(piles, h)` | see below | see below | see below |

**search_rotated(items, target):** sorted list of DISTINCT integers rotated by any amount (0
included); returns the index of `target` or −1. Closed interval `[lo, hi]`; at each step one half
is sorted (`items[lo] <= items[mid]` → left half sorted); keep the half that can contain target.

**jump_search:** `step = floor(sqrt(n))` computed with integer arithmetic (no floating sqrt needed;
must be ≥ 1 for n ≥ 1). `prev = 0, end = step`; while `end < n and items[end−1] < target`:
`prev = end, end += step`. Then scan `[prev, min(end, n))` left to right: return the first index
equal to target; stop with −1 at the first element greater than target. Empty → −1.

**interpolation_search:** `lo = 0, hi = n−1`; loop while `lo <= hi and items[lo] <= target <= items[hi]`:
if `items[hi] == items[lo]` probe `pos = lo` (the whole range equals target; avoids division by
zero), else `pos = lo + (target − items[lo]) * (hi − lo) // (items[hi] − items[lo])` (numerator ≥ 0,
denominator > 0, so floor = truncation in every language; use 64-bit for the product). On a hit,
step left while `items[pos−1] == target` and return `pos`. `items[pos] < target` → `lo = pos+1`,
else `hi = pos−1`. Loop exit → −1.

**exponential_search:** empty → −1. `bound = 1`; while `bound < n and items[bound] < target`:
`bound *= 2`. Then lower bound over the half-open range `[bound // 2, min(bound, n−1) + 1)`; return
that index if it is in range and holds target, else −1.

**ternary_search(items):** precondition: strictly increasing then strictly decreasing (either part
may be empty, so a strictly monotone list qualifies). `lo = 0, hi = n−1`; while `hi − lo > 2`:
`m1 = lo + (hi − lo) // 3`, `m2 = hi − (hi − lo) // 3`; if `items[m1] < items[m2]` then `lo = m1+1`
else `hi = m2−1` (equality can only happen with the peak strictly between m1 and m2, so this is
safe). Finally scan `[lo, hi]` and return the first index of the largest value.
**Plateaus** (equal neighbours) violate the precondition. The algorithm stays deterministic but may
return a non-maximum, e.g. `[0,0,0,0,0,0,0,9,0]` returns 0 (m1 = 2, m2 = 6 compare equal and the peak
is discarded). Implementations need not detect plateaus; fixtures contain none (also no flat peak).

**integer_sqrt(n):** `floor(sqrt(n))` for `0 <= n <= 2^53 − 1`; `n < 0` → error. Binary search on the
answer over `[0, n+1)`. Must not overflow: compare `mid <= n / mid` (integer division, mid > 0) or cap
the upper bound at 3037000500; `mid * mid` in 64-bit overflows for n near 2^53 when hi starts at n+1.
(R doubles: `mid * mid` is fine because precision is only lost far from equality.)

**ship_within_days(weights, days):** packages must ship in the given order; each day loads a
contiguous run whose total ≤ capacity. Return the minimum capacity that needs ≤ `days` days. Search
`[max(weights), sum(weights)]` for the first feasible value (greedy day count: start a new day when
`load + w > capacity`). Errors: empty `weights`, any weight ≤ 0, `days < 1`.
Complexity O(n log(sum)) / O(1).

**min_eating_speed(piles, h)** (Koko): minimum integer speed `k ≥ 1` with
`sum(ceil(p / k)) <= h`; `ceil(p/k) = (p + k − 1) // k`. Search `[1, max(piles)]`. Errors: empty
`piles`, any pile ≤ 0, `h < len(piles)` (impossible: each pile needs ≥ 1 hour).
Complexity O(n log(max pile)) / O(1).

### Fixture keys in `algorithms/searching.json`

| key | shape | functions | compare |
|---|---|---|---|
| `cases` (existing) | `{name, array, target, binary_search, lower_bound}` | `binary_search`, `jump_search`, `interpolation_search`, `exponential_search` all vs field `binary_search`; `lower_bound` vs `lower_bound` | exact |
| `sorted_search` | `{name, array, target, expected, lower_bound}` | the four in `sorted_search_algorithms` vs `expected`; `lower_bound` vs `lower_bound` | exact |
| `linear_search` | `{name, array, target, expected}` | `linear_search` | exact |
| `search_rotated` | `{name, array, target, expected}` | `search_rotated` | exact |
| `ternary_search` | `{name, array, expected}` (int or "error") | `ternary_search` | exact |
| `integer_sqrt` | `{n, expected}` (int or "error") | `integer_sqrt` | exact |
| `ship_within_days` | `{name, weights, days, expected}` | `ship_within_days` | exact |
| `min_eating_speed` | `{name, piles, h, expected}` | `min_eating_speed` | exact |

### Named bug ideas (searching)
* `interpolation_search_all_equal_divides_by_zero` (`sorted_search` "all equal hit/miss").
* `jump_search_returns_non_leftmost_duplicate` ("long block of duplicates", "duplicates straddle a jump block").
* `exponential_search_skips_index_zero_or_last` ("multiples of three first", "target at index 16 of 17").
* `integer_sqrt_mid_squared_overflows` (`integer_sqrt` n = 9007199254740991).
* `binary_search_mid_overflow` (`(lo + hi) / 2` in 32-bit; unit test with a large virtual range).
* `ship_capacity_lower_bound_below_heaviest_package` (starting at 1 instead of `max(weights)` gives
  a capacity that cannot carry the heaviest package: "single package", "one per day").
* `koko_hours_float_ceil` (floating `ceil(p / k)` on huge piles: "huge pile").

---

## 3. Graph traversal — `algorithms/graphtraversal/<folder>/`

| folder | function | output | complexity |
|---|---|---|---|
| `bfs` (existing) | `bfs(n, edges, directed, source)` | visit order from `source`; a vertex is marked seen when ENQUEUED; neighbours in adjacency order; uses the tutorial queue | O(V + E) / O(V) |
| `dfs` (existing) | `dfs(n, edges, directed, source)` | PRE-order of a RECURSIVE DFS, neighbours in adjacency order. An iterative version must produce exactly this order (push neighbours in reverse, or keep a per-vertex neighbour index) | O(V + E) / O(V) |
| `cycledetection` | `has_cycle(n, edges, directed)` | bool | O(V + E) / O(V + E) |
| `connectedcomponents` | `connected_components(n, edges)` | normalised list of components (edges always treated as undirected; isolated vertices are singletons) | O(V + E) |
| `bipartitecheck` | `is_bipartite(n, edges)` → bool; `bipartite_coloring(n, edges)` → list of 0/1 per vertex, or `[]` when not bipartite | edges treated as undirected | O(V + E) |

Errors for all: the shared graph validation (bad `n`, endpoint or source) → "error". Weights in
edges are ignored by every function in this category.

**has_cycle semantics (multigraph):**
* Directed: three-colour DFS over start vertices 0..n−1; an edge to a GREY (on-stack) vertex is a
  cycle; edges to BLACK vertices are not (diamond `0→1→3, 0→2→3` is acyclic). Self-loop = cycle.
* Undirected: self-loop = cycle; two parallel edges `u–v` = cycle (length-2 cycle in a multigraph);
  a single edge is not. With DFS, skip only the EDGE you arrived by (track the edge index), not all
  edges back to the parent vertex. Union-find over the edge list (cycle iff an edge joins two
  vertices already in one set) gives the same answer and is acceptable.

**bipartite_coloring canonical form:** for each component, its smallest vertex gets colour 0
(process start vertices in ascending order). A connected bipartite graph has exactly two
2-colourings, so this pins one regardless of BFS/DFS. A self-loop makes the graph non-bipartite.
`n = 0` → `is_bipartite` true and colouring `[]` (so an empty colouring alone does not mean "not
bipartite"; tests use both fields).

### Fixture keys in `algorithms/graphtraversal.json`

| key | shape | compare |
|---|---|---|
| `traversal` | `{name, n, directed, edges, source, bfs, dfs}` (first 5 cases copied from graph.json) | exact; "error" cases have both fields "error" |
| `cycle_detection` | `{name, n, directed, edges, expected}` (bool or "error") | exact |
| `connected_components` | `{name, n, edges, expected}` | exact after normalising the implementation's output (or produce it normalised) |
| `bipartite` | `{name, n, edges, expected, coloring}` | `expected` vs `is_bipartite`, `coloring` vs `bipartite_coloring`, exact |

### Named bug ideas (graph traversal)
* `bfs_marks_seen_on_dequeue` (duplicate visits: "undirected cycle", "self-loop and parallel edges").
* `iterative_dfs_visits_neighbours_in_reverse` ("dfs goes deep before wide", "directed: edge order decides").
* `undirected_cycle_check_counts_parent_edge` ("undirected single edge is not a cycle") and its
  opposite `undirected_cycle_check_skips_parallel_edge` ("undirected parallel edges").
* `directed_cycle_check_uses_visited_not_on_stack` ("directed diamond is acyclic", "directed cross edge to finished vertex").
* `cycle_check_only_from_vertex_zero` ("directed cycle not reachable from 0", "undirected cycle in second component").
* `bipartite_check_ignores_other_components` ("odd cycle in second component").

---

## 4. Shortest paths — `algorithms/shortestpath/<folder>/`

| folder | function | output | errors | complexity |
|---|---|---|---|---|
| `dijkstra` (existing) | `dijkstra(n, edges, directed, source)` | list of distances, **−1** for unreachable | validation; ANY negative weight → error | O((V+E) log V) with a heap (O(V²) array version also fine) |
| `bellmanford` | `bellman_ford(n, edges, directed, source)` | list of distances, **null** for unreachable (−1 is a real distance here) | validation; negative cycle REACHABLE from source → error | O(V·E) / O(V) |
| `floydwarshall` | `floyd_warshall(n, edges, directed)` | n×n matrix, `[i][j]` = distance, **null** if unreachable, `[i][i] = 0` | validation; ANY negative cycle anywhere → error (whole call) | O(V³) / O(V²) |
| `astar` | `astar_grid(grid, start, goal)` | number of moves on a shortest path, or −1 | see below | O(RC log RC) / O(RC) |

**Bellman-Ford details.** Arcs: each edge `u→v`; undirected edges contribute both `u→v` and `v→u`
(so a negative undirected edge is a negative cycle and gives "error" if reachable). Up to `n−1`
rounds relaxing all arcs in edge order (early exit allowed), never relaxing from an unreachable
tail. Then one more check round: any further improvement → error. A negative cycle the source cannot
reach is ignored; its vertices are null.

**Floyd-Warshall details.** Init `d[i][i] = 0`, everything else null; each edge sets
`d[u][v] = min(d[u][v], w)` (both directions if undirected), so parallel edges keep the cheapest and a
positive self-loop never beats 0 while a negative self-loop makes `d[u][u] < 0`. Triple loop with `k`
outermost, treating null as +∞. Afterwards if any `d[i][i] < 0` → error (even if some vertices cannot
reach the cycle: one rule, easy to test). `n = 0` → `[]`.

**A* grid encoding.** `grid` = list of equal-length strings, `'.'` open, `'#'` wall. `start`,
`goal` = `[row, col]`, row 0 is the first string. Moves: up `(−1,0)`, down `(+1,0)`, left `(0,−1)`,
right `(0,+1)` (expand in this order), cost 1 each, no diagonals. Heuristic: Manhattan distance to
goal (admissible and consistent → the first time the goal is popped its cost is optimal). Heap order
in the reference: `(f, h, insertion counter)`; the fixture only checks the LENGTH, so heap tie-breaks
do not matter. Rules: start == goal (open) → 0; start or goal ON a wall → −1 (no path, not an error);
no path → −1. Errors: start or goal outside the grid, empty grid, ragged rows, any character other
than `.`/`#` (fixtures only test the out-of-bounds errors).

### Fixture keys in `algorithms/shortestpath.json`

| key | shape | compare |
|---|---|---|
| `dijkstra` | `{name, n, directed, edges, source, distances}` (first 3 copied from graph.json `shortest_path`) | exact (`distances` may be "error") |
| `bellman_ford` | `{name, n, directed, edges, source, distances}`, `distances` entries int or null | exact (null ↔ your "no value") |
| `floyd_warshall` | `{name, n, directed, edges, expected}`, matrix with nulls or "error" | exact |
| `astar` | `{name, grid, start, goal, expected}` | exact |

### Named bug ideas (shortest paths)
* `dijkstra_distance_overflow_32_bit` ("distances above 32 bits").
* `dijkstra_accepts_negative_weights` ("negative weight is an error").
* `bellman_ford_relaxes_from_unreachable_vertex` (infinity + negative weight: "negative cycle unreachable").
* `bellman_ford_single_pass` ("edges listed backwards need several passes").
* `bellman_ford_undirected_negative_edge_not_reported` ("undirected negative edge is a negative cycle").
* `floyd_warshall_k_loop_not_outermost` ("classic directed", "undirected").
* `astar_inadmissible_heuristic_or_closed_too_early` ("heuristic points into a dead end", "long corridor").

---

## 5. Minimum spanning tree — `algorithms/minimumspanningtree/<folder>/`

Both functions take `(n, edges)`; edges are UNDIRECTED, `w` defaults to 1, negative weights are
allowed, self-loops are never chosen, parallel edges are allowed. Both return the minimum spanning
**forest** of the whole graph (`n − components` edges), so a disconnected graph is not an error.
Errors: shared validation. Return value: list of chosen edges `[u, v, w]`.

| folder | function | exact definition | complexity |
|---|---|---|---|
| `kruskal` | `kruskal(n, edges)` | STABLE sort of the edges by weight (ties keep input order); accept an edge iff union-find says its endpoints are in different sets (union by rank + path compression, in `graphutil/` or alongside). Return accepted edges in acceptance order, each exactly as given in the input (`[u, v, w]`, orientation unchanged, `w` filled in as 1 if missing). | O(E log E) / O(V) |
| `prim` | `prim(n, edges)` | Lazy Prim with a binary min-heap; grow from vertex 0, and whenever the heap empties restart from the smallest vertex not yet in the forest. Returned edges `[u, v, w]` with `u` already in the tree. Heap tie-breaks are NOT specified (see comparison). | O(E log E) / O(V + E) |

### Fixture key `mst` in `algorithms/minimumspanningtree.json`

`{name, n, edges, total_weight, edge_count, kruskal_edges, mst_unique, normalised_edges}`; for an
invalid graph every result field is "error" (both functions must fail).

* Kruskal: `sum(w)` == `total_weight`, `len` == `edge_count`, and the list equals `kruskal_edges`
  EXACTLY (order and orientation).
* Prim: `sum(w)` == `total_weight` and `len` == `edge_count` always; when `mst_unique` is true also
  `normalise(result)` == `normalised_edges`, where `normalise` maps each edge to
  `[min(u,v), max(u,v), w]` and sorts the list lexicographically. (When the MST is not unique, Prim
  may legitimately pick a different edge set of the same weight.) A test may additionally check that
  the result is acyclic.

### Named bug ideas (MST)
* `kruskal_unstable_sort_on_ties` ("ties keep input order in kruskal").
* `prim_only_spans_component_of_vertex_zero` ("disconnected gives a forest").
* `mst_accepts_negative_self_loop` ("self-loop ignored").
* `prim_without_stale_entry_check_adds_vertex_twice` ("parallel edges keep the cheapest", "cheapest edge first found late by prim").

---

## 6. Graph ordering — `algorithms/graphordering/<folder>/`

All take `(n, edges)` with edges DIRECTED (weights ignored). Errors: shared validation.

| folder | function | exact definition | complexity |
|---|---|---|---|
| `topologicalsortkahn` (existing) | `topological_sort_kahn(n, edges)` | in-degrees counted over all edges (parallel edges count twice, a self-loop counts on its own vertex); FIFO queue seeded with all in-degree-0 vertices in ascending id; pop, append, decrement neighbours in adjacency order and enqueue each one the moment it reaches 0. If fewer than n vertices are output (cycle or self-loop) → `[]`. | O(V + E) |
| `topologicalsortdfs` | `topological_sort_dfs(n, edges)` | DFS started from vertices 0, 1, …, n−1 in ascending order (skipping visited ones), neighbours in adjacency order; append a vertex to `post` when it FINISHES; answer = `post` reversed. A GREY (on-stack) neighbour or a self-loop means a cycle → `[]`. Example: no edges, n = 3 → `[2, 1, 0]`. | O(V + E) |
| `kosaraju` | `kosaraju(n, edges)` | pass 1: DFS over 0..n−1 recording finish order; pass 2: DFS on the transposed graph in decreasing finish time; each tree is an SCC. Output normalised. | O(V + E) |
| `tarjan` | `tarjan(n, edges)` | one DFS with discovery index / low-link and an explicit stack; `low[u] = min(low[u], index[v])` only for `v` still ON the stack. Output normalised. | O(V + E) |

`n = 0` → `[]` for all four (for the topological sorts this is the same value as "cycle"; that is
intended). SCC normalisation makes the internal DFS order irrelevant; a self-loop does not merge
anything (the vertex is a singleton SCC).

### Fixture keys in `algorithms/graphordering.json`

| key | shape | compare |
|---|---|---|
| `topological` | `{name, n, edges, kahn, dfs}` (first 4 copied from graph.json `topological`, field `order` renamed `kahn`) | `kahn` vs `topological_sort_kahn`, `dfs` vs `topological_sort_dfs`, exact |
| `strongly_connected_components` | `{name, n, edges, expected}` | `kosaraju` and `tarjan` both, exact after normalisation |

### Named bug ideas (graph ordering)
* `kahn_uses_stack_instead_of_fifo_queue` ("course schedule", "two sources, edge order matters").
* `topological_dfs_forgets_to_reverse_post_order` ("chain", "no edges").
* `topological_dfs_misses_cycle_via_visited_flag_only` ("cycle not reachable from 0", "self-loop is a cycle").
* `tarjan_low_link_uses_vertices_not_on_stack` ("two cycles joined one way", "components discovered from high vertex").
* `kosaraju_second_pass_on_original_graph` ("classic").

---

## 7. Case counts (current reference)

| file | key: cases |
|---|---|
| sorting.json | cases 8 (existing), extra_cases 13, wide_range_cases 3, stability_cases 7 |
| searching.json | cases 10 (existing), sorted_search 23, linear_search 6, search_rotated 10, ternary_search 11, integer_sqrt 16, ship_within_days 10, min_eating_speed 9 |
| graphtraversal.json | traversal 13, cycle_detection 16, connected_components 8, bipartite 11 |
| shortestpath.json | dijkstra 11, bellman_ford 12, floyd_warshall 13, astar 11 |
| minimumspanningtree.json | mst 13 |
| graphordering.json | topological 12, strongly_connected_components 9 |

Largest inputs: 150-element sort cases, 100 stability records, 100-element search arrays; every
file runs in well under a second with naive implementations.
