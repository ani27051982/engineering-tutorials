# Contract: data structures (module `datastructures`)

Reference: `tools/reference/datastructures.py` (merged into the fixtures by `build_dsa()`).
If this document and the reference ever disagree, the reference output in the JSON
fixtures wins, and the disagreement is a bug to report.

Scope: the 10 new topics (hashtable, heap, binarytree, balancedtree, trie, graph,
disjointset, rangequery, string, matrix) plus three new variants in existing topics
(linkedlist doubly and circular, queue deque).

---------------------------------------------------------------------------------
## 0. Conventions that apply to every item

### 0.1 Fixture shapes
All files are under `dsa/fixtures/regression/datastructures/`. Every top-level key
maps to a **list of cases**, exactly like the existing `"cases"` keys.

* **Operation-script case**: `{"name", "args"?, "ops", "expected"}`.
  Build ONE fresh object per case with the positional constructor arguments in `args`
  (no `args` key = no-argument constructor), then apply every `[op, ...op_args]` in
  order. `expected[i]` is the result of `ops[i]`:
  * `null`: the operation returns nothing (mutator). Compare that it returned nothing /
    did not fail.
  * `"error"`: the operation must fail (exception, `Err`, error value, `stop()`).
    The object must still be usable afterwards: a failed operation changes nothing.
  * anything else: compare **exactly** (deep equality of lists, ints, strings, bools).
* **Function case** (`string.json` except `builder`, `matrix.json`,
  `binarytree.json` key `from_level_order`): named input fields plus `expected`;
  `expected` is the return value or `"error"`.
* JSON ops names are snake_case; map them to your naming (`to_list_reverse` →
  `toListReverse`, `ToListReverse`, ...). Field order in a case is irrelevant.
* **Every comparison in this module is exact.** Where a structure has no natural
  order (hash-table keys, graph edges, disjoint-set groups) the *operation itself*
  returns a sorted list, so there is nothing to normalise in the test.
* Indices are 0-based plain integers. **Negative indices are errors**, never
  Python-style "from the end".
* "Floored modulo" below means the result is in `[0, m)`: Python `%`, R `%%`,
  Rust `rem_euclid`; Java/JS/Go need `((a % m) + m) % m`.

### 0.2 Files and keys produced
| file | keys (cases) |
|---|---|
| `linkedlist.json` | existing `cases` (unchanged), **new** `doubly` (7), `circular` (9) |
| `queue.json` | existing `cases` (unchanged), **new** `deque` (6) |
| `hashtable.json` | `chaining` (9), `linearprobing` (9) |
| `heap.json` | `minheap` (6), `maxheap` (6), `priorityqueue` (6) |
| `binarytree.json` | `cases` (10), `from_level_order` (15) |
| `balancedtree.json` | `avl` (19), `redblack` (25) |
| `trie.json` | `cases` (7) |
| `graph.json` | `cases` (6), run against BOTH representations |
| `disjointset.json` | `cases` (7) |
| `rangequery.json` | `segmenttree` (5), `fenwicktree` (6) |
| `string.json` | `builder` (6), `reverse_words` (7), `is_anagram` (9), `rle_encode` (8), `rle_decode` (11), `longest_common_prefix` (9) |
| `matrix.json` | `add` (8), `multiply` (9), `transpose` (7), `rotate_clockwise` (8), `spiral_order` (10), `search_sorted` (14) |

Total: 264 cases (22 in new keys of existing files, 242 in new files).

Replaying the new keys of `linkedlist.json` / `queue.json` belongs in a NEW regression
test file per variant (e.g. "doubly linked list fixtures"), so the existing test file
for `"cases"` is not edited.

### 0.3 Values
All values in these fixtures are integers, booleans, ASCII strings, `null`, or lists
of those. Element types: integers unless stated otherwise (priority-queue values,
trie words and string-builder text are strings).

---------------------------------------------------------------------------------
## 1. linkedlist / doubly

* Folder: `datastructures/linkedlist/` (new file next to the singly list), type `doubly_linked_list`.
* Representation: nodes with `value`, `prev`, `next`; `head` and `tail`; a size counter.
  Invariants: `head.prev` and `tail.next` are null; `n.next.prev == n` for every
  node; head and tail are both null exactly when empty.
* Fixture: `linkedlist.json` key `doubly`; constructor takes no arguments.

| op | result | errors |
|---|---|---|
| `push_front(x)`, `push_back(x)` | null | — |
| `pop_front()`, `pop_back()` | removed value | empty |
| `peek_front()`, `peek_back()` | value | empty |
| `get(i)` | value at index i | `i < 0` or `i >= size` |
| `insert(i, x)` | null; afterwards `get(i) == x`; `i == size` appends | `i < 0` or `i > size` |
| `remove_at(i)` | removed value | `i < 0` or `i >= size` |
| `find(x)` | index of first occurrence, or -1 | — |
| `remove(x)` | true if the FIRST occurrence was removed, false if absent | — |
| `reverse()` | null (in place: swap prev/next of every node, swap head/tail) | — |
| `size()` | int | — |
| `to_list()` | values head → tail | — |
| `to_list_reverse()` | values tail → head, walking `prev` links | — |

Complexity: push/pop/peek at both ends O(1); `get`/`insert`/`remove_at` O(min(i, n−i))
(walk from the nearer end; not observable, but document it); `find`, `remove`,
`reverse`, `to_list*` O(n).

Named bugs:
* `doubly_pop_last_node_clears_both_head_and_tail`: popping the only node must null
  both ends (otherwise `to_list_reverse` still shows it).
* `doubly_insert_middle_fixes_both_back_links`: `insert` in the middle forgets
  `after.prev = node`, so `to_list_reverse` skips the new node.
* `doubly_reverse_swaps_head_and_tail`.

## 2. linkedlist / circular

* Folder: `datastructures/linkedlist/`, type `circular_linked_list`.
* Representation: singly linked nodes in a ring; keep ONLY a `tail` pointer
  (`tail.next` is the head) and a size counter. Empty ⇔ `tail` is null; a single
  node points to itself.
* Fixture: `linkedlist.json` key `circular`; no constructor arguments.

| op | result | errors |
|---|---|---|
| `push_front(x)` | null | — |
| `push_back(x)` | null (implement as push_front + `tail = tail.next`) | — |
| `pop_front()` | removed value | empty |
| `peek_front()`, `peek_back()` | value | empty |
| `rotate(k)` | null; head moves forward k steps (`[1,2,3,4,5]` rotate 2 → `[3,4,5,1,2]`); uses `k mod size`; no-op on an empty list | `k < 0` (checked even when empty) |
| `cycle(n)` | the first n values met walking `next` from the head, wrapping around (`[1,2,3]`, 7 → `[1,2,3,1,2,3,1]`); empty list → `[]` | `n < 0` |
| `find(x)` | index from the head of the first occurrence, or -1 | — |
| `remove(x)` | bool, first occurrence counting from the head | — |
| `josephus(k)` | list of values in elimination order; the list is EMPTY afterwards | `k < 1` (checked even when empty) |
| `size()`, `to_list()` | int, values from the head once round | — |

`josephus(k)` exactly: counting starts at the head, which counts as 1; the k-th node
is removed; counting restarts at the node after the removed one. Values 1..7, k=3 →
`[3,6,2,7,5,1,4]`. Empty list → `[]`.

Complexity: push_front/push_back/pop_front/peeks O(1); rotate O(k mod n);
cycle O(n_requested); find/remove/to_list O(n); josephus O(n·k).

Named bugs:
* `circular_remove_tail_moves_tail_back`: removing the tail node must make its
  predecessor the new tail (else `peek_back`/`push_back` use a detached node).
* `circular_single_node_points_to_itself`: `cycle(3)` on one element is `[x,x,x]`;
  popping it must leave `tail = null`.
* `circular_rotate_uses_k_mod_size`: `rotate(13)` on 5 elements is `rotate(3)`, in O(n).

## 3. queue / deque

* Folder: `datastructures/queue/`, type `deque`. Double-ended queue on a circular buffer.
* Capacity starts at **4** and **doubles** when a push (either end) finds the buffer
  full; it never shrinks. Element i lives at `buf[(head + i) mod capacity]`.
  Growing copies the elements in logical order into slots `0..size-1`, `head = 0`.
  `push_front` does `head = (head - 1) floor-mod capacity` (see 0.1).
* Fixture: `queue.json` key `deque`; no constructor arguments.

| op | result | errors |
|---|---|---|
| `push_front(x)`, `push_back(x)` | null | — |
| `pop_front()`, `pop_back()` | value | empty |
| `peek_front()`, `peek_back()` | value | empty |
| `get(i)` | i-th from the front | `i < 0` or `i >= size` |
| `size()`, `is_empty()`, `capacity()` | int / bool / int | — |
| `to_list()` | front → back | — |

Complexity: all O(1) except a push that grows (O(n), amortised O(1)) and `to_list` O(n).

Named bugs:
* `deque_push_front_wraps_below_zero`: truncating `%` gives head = -1.
* `deque_grow_while_wrapped_keeps_order`: copying the raw array instead of unrolling.
* `deque_pop_back_index_uses_head_plus_size_minus_one`.

---------------------------------------------------------------------------------
## 4. hashtable

* Folder: `datastructures/hashtable/`, types `chaining_hash_table` and
  `linear_probing_hash_table` (one file each).
* Keys and values are integers (an implementation may be generic, but integer keys
  must use exactly the bucket function below).
* **Bucket function**: `bucket(key, capacity) = key floor-mod capacity` (identity hash),
  so `bucket(-1, 8) = 7`. Defined so that the fixtures' collisions are real
  (1, 9, 17, −7 all collide at capacity 8). The fixtures never observe bucket
  contents or iteration order.
* **Initial capacity 8, maximum load factor 3/4**, compared in integers.
* Fixtures: `hashtable.json` keys `chaining` and `linearprobing`. The two keys hold
  the SAME scripts; with this policy the capacities agree too.

Common operations:

| op | result | errors |
|---|---|---|
| `put(k, v)` | `true` if k was new, `false` if an existing value was replaced | — |
| `get(k)` | value | k absent |
| `contains(k)` | bool | — |
| `remove(k)` | `true` if removed, `false` if absent | — |
| `size()`, `is_empty()`, `capacity()` | | — |
| `keys()` | keys sorted ascending | — |
| `items()` | `[[k, v], ...]` sorted by key | — |

### 4.1 Separate chaining
Each bucket is a list of entries. `put` scans the chain; an existing key is updated
in place (never resizes). For a NEW key: if `4 * (size + 1) > 3 * capacity`, double
the capacity and re-bucket every entry (buckets 0..cap−1, each chain front to back,
appending to the new chains), then append the new entry at the END of its chain.
`remove` deletes the entry from its chain. Never shrinks.

### 4.2 Open addressing, linear probing
Slots are EMPTY, TOMBSTONE or an entry. Probe sequence: `bucket(k), +1, +2, ...` mod
capacity. `get`/`contains`/`remove` stop at the first EMPTY slot and walk past
tombstones. `remove` replaces the entry with a TOMBSTONE (never with EMPTY).
`put(k, v)` exactly:
1. Probe until EMPTY or k; remember the first tombstone seen. Found k → update, return false.
2. k is new. If `4 * (size + tombstones + 1) > 3 * capacity`: rebuild. The new
   capacity is `2 * capacity` if `4 * (size + 1) > 3 * capacity`, otherwise the SAME
   capacity (the rebuild only clears tombstones). Rebuild = re-insert live entries,
   old slots in order 0..cap−1, into an all-EMPTY table. Then store k in the first
   EMPTY slot of its probe sequence.
3. No rebuild: store k in the first tombstone seen in step 1 (tombstones −1), else in
   the EMPTY slot that ended the probe.

Consequence (checked in the fixtures): the capacity only depends on the largest number
of live keys so far (nothing shrinks), exactly as for chaining, and the table always keeps
≥ 25% EMPTY slots, so a probe always terminates.

Complexity (both): `put`/`get`/`contains`/`remove` O(1) expected, O(n) worst case;
resize O(n), amortised O(1); `keys`/`items` O(n log n) because of the sort.

Named bugs:
* `probing_remove_leaves_tombstone_not_empty`: after `remove(9)` in the cluster 1, 9, 17
  `get(17)` must still succeed.
* `probing_tombstones_count_toward_load_factor`: fill/delete churn must never leave a
  table with no EMPTY slot (a miss would probe forever).
* `hash_negative_keys_use_floored_modulo`: `-1 % 8` must be bucket 7, not −1.
* `hash_update_does_not_grow_or_double_count`.

---------------------------------------------------------------------------------
## 5. heap

* Folder: `datastructures/heap/`, types `min_heap`, `max_heap`, `priority_queue`.
* Array-backed binary heap: children of i at 2i+1, 2i+2, parent at (i−1)/2. The
  fixtures observe only what comes out, never the array layout, so sift tie-breaks
  are free.
* Fixture: `heap.json` keys `minheap`, `maxheap` (same scripts), `priorityqueue`.

min_heap / max_heap (integers):

| op | result | errors |
|---|---|---|
| `push(x)` | null | — |
| `pop()` | smallest (min) / largest (max) | empty |
| `peek()` | same without removing | empty |
| `heapify(list)` | null; REPLACES the contents with `list`, built bottom-up in O(n) (sift down from index n/2−1 to 0) | — |
| `drain()` | pops everything, in pop order; heap empty afterwards | — (empty → `[]`) |
| `size()`, `is_empty()` | | — |

priority_queue: a MIN-priority queue of `(priority: int, value: string)`, **FIFO among
equal priorities**. Order entries by `(priority, insertion sequence number)`; the
sequence number is a per-queue counter incremented on every push (never reset).

| op | result | errors |
|---|---|---|
| `push(priority, value)` | null | — |
| `pop()`, `peek()` | `[priority, value]` | empty |
| `drain()` | list of `[priority, value]` | — |
| `size()`, `is_empty()` | | — |

Complexity: push/pop O(log n), peek/size O(1), heapify O(n), drain O(n log n).

Named bugs:
* `heap_pop_last_element`: popping the only element must not sift a stale root.
* `heap_sift_down_picks_smaller_child` (larger for max-heap).
* `priority_queue_equal_priorities_are_fifo`: ten equal priorities must come out in
  insertion order (a plain heap scrambles them).

---------------------------------------------------------------------------------
## 6. binarytree

* Folder: `datastructures/binarytree/`, type `binary_tree` (plain binary tree, NOT ordered).
* Constructor `binary_tree(level_order)` from a LeetCode-style level-order list with nulls:
  entry 0 is the root (empty list or a null root → empty tree); then the created nodes
  are taken in FIFO order and each takes the next two entries as left and right child
  (null = no child); nulls get no children; missing trailing entries count as null.
  **Entries left over after no node is waiting for children must all be null,
  otherwise error** (`[1, null, null, 5]`, `[null, 1]`).
* Fixtures: `binarytree.json` key `cases` (op scripts, `args = [level_order]`) and key
  `from_level_order` (function cases `{level_order, expected}`: `expected` is
  `to_level_order()` of the built tree, or `"error"`).

| op | result | errors |
|---|---|---|
| `size()` | node count | — |
| `height()` | nodes on the longest root-to-leaf path; empty 0, single node 1 (same as the BST lesson) | — |
| `preorder()`, `inorder()`, `postorder()` | recursive traversals | — |
| `preorder_iterative()`, `inorder_iterative()`, `postorder_iterative()` | same output, explicit stack, no recursion | — |
| `level_order()` | list of levels top-down, each left → right: `[[1],[2,3],[4]]`; empty → `[]` | — |
| `mirror()` | null; swaps left/right of every node in place | — |
| `to_level_order()` | inverse of the constructor: BFS emitting the value of each node and `null` for each missing child of an existing node, then trailing nulls removed; empty → `[]` | — |
| `lca(a, b)` | value of the lowest common ancestor | a or b not in the tree |

LCA rules: a node is its own ancestor (`lca(x, x) = x`, `lca(parent, child) = parent`).
Each value is located by its FIRST occurrence in preorder (only matters with duplicate
values; fixtures with LCA ops use distinct values). Missing value → error (the common
recursive LCA that returns the one found node is wrong here).

Complexity: every operation O(n) time; recursion/stack O(h) space; level_order O(w).

Named bugs:
* `binary_tree_null_nodes_do_not_take_children`: `[1, null, 2, 3]` puts 3 under 2.
* `postorder_iterative_visits_right_subtree_before_parent`.
* `lca_missing_value_is_error_not_the_other_node`.

---------------------------------------------------------------------------------
## 7. balancedtree

Folder: `datastructures/balancedtree/`, types `avl_tree` and `red_black_tree`.
Both store distinct integers (duplicates rejected). Fixture: `balancedtree.json`
keys `avl`, `redblack`. Both shapes are deterministic under the rules below, so the
fixtures compare the exact shape; `validate()` and `height()` cover the invariants.
The reference generator also checks that the fixtures reach every rotation /
fix-up case (both mirror images) and refuses to write fixtures otherwise.

### 7.1 AVL
Recursive insert/remove; each node stores its height (leaf = 1).
`balance(n) = height(left) − height(right)`. After the recursive call, every node on
the way back up is rebalanced with exactly:
* `balance > 1`: if `balance(left) < 0` rotate left at the left child first; then rotate right.
* `balance < −1`: if `balance(right) > 0` rotate right at the right child first; then rotate left.
So a child with balance 0 (possible only on removal) gets a SINGLE rotation.
Remove with two children: copy the in-order SUCCESSOR (min of right subtree) into the
node, then remove the successor's value from the right subtree (same as the BST lesson).

| op | result | errors |
|---|---|---|
| `insert(x)` | true if added, false if duplicate | — |
| `remove(x)` | true if removed, false if absent | — |
| `contains(x)`, `size()` | | — |
| `height()` | nodes on longest path; empty 0 | — |
| `min()`, `max()` | | empty |
| `inorder()`, `preorder()` | value lists | — |
| `validate()` | true iff strict BST order, every stored height correct, every `|balance| ≤ 1`, size matches | — (always true for a correct tree) |

Height bound to assert in unit tests: `h < 1.4405·log2(n + 2) − 0.3277`.
Complexity: insert/remove/contains O(log n); traversals O(n); validate O(n).

### 7.2 Red-black (CLRS)
Follow CLRS (3rd/4th ed.) `RB-INSERT` + `RB-INSERT-FIXUP` and `RB-DELETE` +
`RB-DELETE-FIXUP` literally, with these fixed choices:
* a new node is red; fix-up cases: uncle red → recolour and move up; uncle black and
  z is an "inner" child → rotate at the parent first; then recolour parent black,
  grandparent red, rotate at the grandparent; finally colour the root black.
* delete with two children uses the in-order SUCCESSOR (min of right subtree), which
  takes over the deleted node's colour; fix-up runs iff the removed colour was black,
  with the four CLRS cases (sibling red; sibling black with two black children;
  near nephew red & far nephew black; far nephew red) and their mirrors.
* A sentinel nil node (as in CLRS) is recommended: the delete fix-up needs the parent
  of a nil x. Copying the successor's value into z instead of relinking nodes gives
  identical values and colours and is allowed.
* Left-leaning red-black trees are NOT allowed (different shapes).

| op | result | errors |
|---|---|---|
| `insert(x)`, `remove(x)`, `contains(x)`, `size()`, `height()`, `min()`, `max()`, `inorder()` | as AVL | as AVL |
| `preorder_colors()` | preorder as `[[value, "R" or "B"], ...]` | — |
| `black_height()` | black nodes from the root down to a nil leaf, root included, nil excluded; empty 0, single node 1 | — |
| `validate()` | true iff root black, no red node with a red child, equal black height on every path, strict BST order (and parent links consistent, if you keep them), size matches | — |

Height bound: `h ≤ 2·log2(n + 1)`. Complexity: O(log n) per insert/remove/contains.

Named bugs (both trees):
* `avl_remove_with_balanced_child_uses_single_rotation`: insert 2,1,4,3,5, remove 1 → preorder `[4,2,3,5]`.
* `avl_height_updated_after_rotation_bottom_up` (update the lower node first).
* `rb_delete_fixup_handles_nil_x_with_parent`: deleting a black leaf (x is nil) must still
  find the sibling through x's parent.
* `rb_root_is_recoloured_black_after_insert_fixup`.

---------------------------------------------------------------------------------
## 8. trie

* Folder: `datastructures/trie/`, type `trie`. Words are ASCII strings (any printable
  ASCII; the fixtures use letters only, including uppercase), so children must be a
  map keyed by character (or an array of 128), not an array of 26.
  The empty string is a valid word (stored at the root).
* Fixture: `trie.json` key `cases`; no constructor arguments.

| op | result |
|---|---|
| `insert(word)` | true if new, false if already present |
| `search(word)` | bool: word stored |
| `starts_with(prefix)` | bool: **some stored word** starts with prefix (so an empty trie answers false for `""`) |
| `count_prefix(prefix)` | number of stored words starting with prefix (`""` → size) |
| `autocomplete(prefix)` | all stored words starting with prefix (including the prefix itself if stored), sorted by ASCII code (`"Band" < "b" < "ban"`) |
| `delete(word)` | true if it was stored; removes it and **prunes** every node that no longer lies on the path of a stored word (the root is never removed) |
| `size()` | number of stored words |
| `node_count()` | nodes including the root: always `1 + number of distinct non-empty prefixes of stored words` |

No errors in this API. Complexity: insert/search/starts_with/delete O(L);
count_prefix and autocomplete O(L + size of the subtree) (a per-node counter for
count_prefix is allowed: the output is the same).

Named bugs:
* `trie_delete_prunes_dead_branches`: after deleting "apply", `starts_with("appl")` is false.
* `trie_delete_prefix_word_keeps_longer_words`: deleting "an" keeps "ant".
* `trie_empty_string_word`.

---------------------------------------------------------------------------------
## 9. graph (data structure)

* Folder: `datastructures/graph/`, types `adjacency_list_graph` and
  `adjacency_matrix_graph` with the SAME interface. Constructor `(n, directed)`:
  vertices `0..n−1` (fixed); `n < 0` is an error (not in fixtures).
* Simple, unweighted graph: no self-loops, no parallel edges. An undirected edge is
  stored in both directions and counted once.
* Fixture: `graph.json` key `cases`, `args = [n, directed]`. Run every case against
  BOTH types (the reference checks they agree).

| op | result | errors |
|---|---|---|
| `add_edge(u, v)` | true if added, false if it already existed (for undirected, `add_edge(3,0)` after `add_edge(0,3)` is false) | u or v out of range; `u == v` |
| `remove_edge(u, v)` | true if removed, false if absent | out of range |
| `has_edge(u, v)` | bool | out of range |
| `neighbors(u)` | **ascending** list (directed: out-neighbours) | out of range |
| `degree(u)` | undirected: neighbour count; directed: out-degree | out of range |
| `in_degree(u)` | directed: edges into u; undirected: same as degree | out of range |
| `edges()` | `[[u, v], ...]` sorted lexicographically; undirected lists each edge once with `u < v` | — |
| `vertex_count()`, `edge_count()` | ints | — |

Note: this class sorts its neighbours; the graph ALGORITHMS (graphutil adjacency
lists) keep edge insertion order. Do not mix them up.

Complexity (list / matrix): add_edge O(deg) / O(1); has_edge O(deg) / O(1);
neighbors O(deg log deg) / O(n); in_degree O(V+E) / O(n); edges O(V + E log E) / O(n²);
space O(V+E) / O(n²).

Named bugs:
* `undirected_remove_edge_removes_both_directions`.
* `graph_rejects_parallel_edges_and_self_loops` (the matrix cannot represent them, so
  both types must refuse).
* `undirected_edges_listed_once`.

---------------------------------------------------------------------------------
## 10. disjointset

* Folder: `datastructures/disjointset/`, type `disjoint_set`; constructor `(n)`,
  elements `0..n−1`.
* Fixture: `disjointset.json` key `cases`, `args = [n]`.
* **Union by rank, exact rule** (it decides which root `find` returns, and the
  fixtures compare roots):
  ```
  ra = find(a); rb = find(b); if ra == rb: return false
  if rank[ra] < rank[rb]: parent[ra] = rb
  elif rank[ra] > rank[rb]: parent[rb] = ra
  else: parent[rb] = ra; rank[ra] += 1        # tie: the FIRST argument's root wins
  return true
  ```
  Path compression (full or halving) is required for the complexity but never
  changes which node is the root.

| op | result | errors |
|---|---|---|
| `find(x)` | representative (root) | x out of range |
| `union(a, b)` | true if two sets were merged, false if already together | out of range |
| `connected(a, b)` | bool | out of range |
| `count()` | number of sets | — |
| `size_of(x)` | size of x's set | out of range |
| `groups()` | every set as an ascending list; sets ordered by their smallest element | — |

Complexity: find/union/connected/size_of O(α(n)) amortised; groups O(n log n).

Named bugs:
* `union_by_rank_tie_makes_first_root_parent`.
* `union_by_rank_increments_rank_only_on_tie`.
* `union_same_set_returns_false_and_keeps_count`.

---------------------------------------------------------------------------------
## 11. rangequery

Folder: `datastructures/rangequery/`, types `segment_tree` and `fenwick_tree`;
constructor `(values: list of ints)`, possibly empty. Fixture: `rangequery.json`
keys `segmenttree`, `fenwicktree`, `args = [values]`.
Ranges are **inclusive** `[l, r]`, 0-based; `l > r`, `l < 0` or `r >= n` is an error.
Elements in the fixtures fit in 32 bits, but sums do not have to, and neither does the
difference of two elements that `update` adds to the Fenwick tree: use 64 bits for both.

segment_tree (range sum AND range min are both required):

| op | result | errors |
|---|---|---|
| `range_sum(l, r)`, `range_min(l, r)` | int | bad range (incl. any range on an empty tree) |
| `update(i, value)` | null; **assignment** `a[i] = value` | bad index |
| `get(i)` | a[i] | bad index |
| `size()`, `to_list()` | | — |

fenwick_tree (1-based internally, `lowbit(i) = i & −i`; keep a copy of the plain values):

| op | result | errors |
|---|---|---|
| `prefix_sum(i)` | `a[0] + ... + a[i]` (inclusive) | `i < 0` or `i >= n` |
| `range_sum(l, r)` | int | bad range |
| `add(i, delta)` | null; `a[i] += delta` | bad index |
| `update(i, value)` | null; `a[i] = value` (done as `add(i, value − a[i])`) | bad index |
| `get(i)`, `size()`, `to_list()` | | `get`: bad index |

Complexity: segment tree build O(n), query/update O(log n), space O(4n). Fenwick build
O(n) (or O(n log n) by repeated add; not observable), prefix/range/add/update O(log n).

Named bugs:
* `segment_tree_update_is_assignment_not_increment` (update the same index twice).
* `fenwick_prefix_sum_is_inclusive`.
* `fenwick_update_delta_needs_64_bits`: `value − a[i]` in 32 bits wraps (from −2·10^9 to 2·10^9 is
  4·10^9), so every later sum is wrong although `get(i)` looks right.
* `range_query_non_power_of_two_length` (n = 7 and n = 11 cases).

---------------------------------------------------------------------------------
## 12. string

Folder: `datastructures/string/`. Fixture: `string.json`.

### 12.1 string_builder (key `builder`, op scripts, no constructor arguments)
A mutable character buffer with an explicit capacity: starts at **16**; when
`length + k` would exceed it, the capacity doubles repeatedly until it fits. Never
shrinks; `clear` keeps the capacity.

| op | result | errors |
|---|---|---|
| `append(s)` | null | — |
| `insert(i, s)` | null; text inserted before index i; `i == length` appends | `i < 0` or `i > length` |
| `delete(start, end)` | null; removes `[start, end)` (half-open) | unless `0 ≤ start ≤ end ≤ length` |
| `char_at(i)` | one-character string | `i < 0` or `i >= length` |
| `reverse()`, `clear()` | null | — |
| `length()`, `capacity()`, `to_string()` | | — |

Complexity: append amortised O(k); insert/delete O(n); char_at O(1); reverse/to_string O(n).

### 12.2 functions (function cases)
* `reverse_words(s) -> string` (key `reverse_words`, field `s`): a word is a maximal run
  of characters other than the space `' '` (only `' '` counts as a separator); output
  the words in reverse order joined by single spaces, no leading/trailing spaces.
* `is_anagram(a, b) -> bool` (fields `a`, `b`): same multiset of characters;
  **case-sensitive, spaces and punctuation count**. O(n) with a count table.
* `rle_encode(s) -> string` (field `s`): every run as decimal count then the character,
  counts of 1 included: `"aaabcc" → "3a1b2c"`, 12 a's → `"12a"`. **Error if s
  contains a digit** (decoding would be ambiguous).
* `rle_decode(s) -> string` (field `s`): grammar `([1-9][0-9]* non-digit)*`. Error on a
  missing count, a count of 0 or with a leading zero, or trailing digits. Adjacent runs
  of the same character are fine (`"2a1a" → "aaa"`).
* `longest_common_prefix(strings) -> string` (field `strings`): `""` for an empty list;
  case-sensitive.

Named bugs:
* `string_builder_insert_triggers_growth` (growth must be checked on insert, not only on append).
* `rle_encode_writes_count_one` / `rle_decode_multi_digit_counts`.
* `reverse_words_collapses_multiple_spaces`.

---------------------------------------------------------------------------------
## 13. matrix

Folder: `datastructures/matrix/`, type `matrix` built from a list of rows (or free
functions over a list of rows; the fixtures only see rows). Fixture: `matrix.json`.
A **valid matrix** is `[]` (0 × 0) or a non-empty list of non-empty rows of equal
length. `[[]]` and ragged rows are errors (raised when the input is read, so every
operation on them yields `"error"`). Results are returned as lists of rows; a 0 × 0
result is `[]`.

| key | fields | result | errors |
|---|---|---|---|
| `add` | `a`, `b` | element-wise sum | shapes differ |
| `multiply` | `a`, `b` | (m×k)·(k×n) → m×n; `[]·[]` → `[]` | `cols(a) != rows(b)` |
| `transpose` | `a` | n×m | — |
| `rotate_clockwise` | `a` | NEW matrix rotated 90° clockwise, m×n → n×m, `out[j][m−1−i] = a[i][j]` | — |
| `spiral_order` | `a` | list: top row left→right, right column down, bottom row right→left, left column up, then inward; a single remaining row or column is walked once | — |
| `search_sorted` | `a`, `target` | `[row, col]` or `[-1, -1]` | — (besides invalid matrix) |

`search_sorted`: rows and columns are ascending. Staircase walk, exactly: start at
the top-right; equal → return it; current > target → move left; else move down.
Return the FIRST position this walk meets (the canonical answer with duplicates).
O(m + n).

Complexity: add/transpose/rotate/spiral O(mn); multiply O(mnk) (Strassen lives in
algorithms/divideandconquer).

Named bugs:
* `spiral_single_row_or_column_not_repeated` (3×4 and 4×3 cases).
* `rotate_clockwise_rectangular_swaps_dimensions`.
* `multiply_checks_inner_dimensions`.

---------------------------------------------------------------------------------
## 14. Decisions the lead may want to double-check
1. Hash table keys are integers with identity hash + floored modulo; capacity rules
   make chaining and probing capacities identical, so no fixture depends on probe
   layout (the probing rebuild-at-same-capacity rule is specified but unobservable
   except through termination).
2. Red-black: CLRS shapes and colours are exact fixtures (`preorder_colors`); LLRB is
   disallowed.
3. Graph data structure: simple unweighted graph, self-loops are errors, neighbours
   sorted ascending (differs from the algorithms' insertion-order adjacency).
4. Binary tree LCA of a missing value is an error; leftover non-null level-order
   entries are an error.
5. `starts_with("")` on an empty trie is false (defined as "some stored word has this prefix").
6. Segment tree must support range min (catalogue said optional).
