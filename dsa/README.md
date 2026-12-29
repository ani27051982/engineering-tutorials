# Data structures and algorithms

The same catalogue in six languages: **15 data structures** and **74 algorithms in 15
categories**. Data structures and algorithms live in separate folders inside each language, and
every algorithm has its own folder, so the same path works everywhere:
`<language>/datastructures/<topic>/` and `<language>/algorithms/<category>/<algorithm>/`.

| | Java | Python | Node.js | Go | Rust | R |
|---|---|---|---|---|---|---|
| Language guide | [java](java/) | [python](python/) | [nodejs](nodejs/) | [go](go/) | [rust](rust/) | [r](r/) |

Each language guide lists every lesson with its API, explains how to run the tests and how to
add a lesson. Every lesson folder has its own README (what it is, how it works step by step,
complexity, when to use it, usage, common mistakes).

## Data structures (`<language>/datastructures/<topic>/`)

Variants (a doubly linked list, a deque, ...) are separate files inside their topic folder.

| Topic | What it is | When to use it | Cost | Lessons |
|---|---|---|---|---|
| `array` | A resizable array that starts at capacity 4 and doubles when full | Indexed access plus appends; the default list | get/set O(1), push amortised O(1), insert/remove O(n) | [J](java/datastructures/array/README.md) · [Py](python/datastructures/array/README.md) · [JS](nodejs/datastructures/array/README.md) · [Go](go/datastructures/array/README.md) · [Rs](rust/datastructures/array/README.md) · [R](r/datastructures/array/README.md) |
| `linkedlist` | Singly linked list (head + tail, in-place reverse), doubly linked list, circular list | Many inserts/removals at known nodes or the ends; no random access needed | push/pop at the ends O(1) (singly pop back O(n)), find O(n) | [J](java/datastructures/linkedlist/README.md) · [Py](python/datastructures/linkedlist/README.md) · [JS](nodejs/datastructures/linkedlist/README.md) · [Go](go/datastructures/linkedlist/README.md) · [Rs](rust/datastructures/linkedlist/README.md) · [R](r/datastructures/linkedlist/README.md) |
| `stack` | LIFO on top of a dynamic array | Undo, bracket matching, iterative DFS, expression evaluation | push amortised O(1), pop and peek O(1) | [J](java/datastructures/stack/README.md) · [Py](python/datastructures/stack/README.md) · [JS](nodejs/datastructures/stack/README.md) · [Go](go/datastructures/stack/README.md) · [Rs](rust/datastructures/stack/README.md) · [R](r/datastructures/stack/README.md) |
| `queue` | FIFO queue on a circular buffer that grows by doubling, and a double-ended queue on the same idea | BFS, task scheduling, sliding-window maxima (deque) | enqueue/push amortised O(1), dequeue/pop O(1) | [J](java/datastructures/queue/README.md) · [Py](python/datastructures/queue/README.md) · [JS](nodejs/datastructures/queue/README.md) · [Go](go/datastructures/queue/README.md) · [Rs](rust/datastructures/queue/README.md) · [R](r/datastructures/queue/README.md) |
| `binarysearchtree` | An unbalanced BST: insert, search, the three delete cases, traversals | Ordered data when inputs are random; the base for balanced trees | O(h) per operation; h = log n when balanced, n when not | [J](java/datastructures/binarysearchtree/README.md) · [Py](python/datastructures/binarysearchtree/README.md) · [JS](nodejs/datastructures/binarysearchtree/README.md) · [Go](go/datastructures/binarysearchtree/README.md) · [Rs](rust/datastructures/binarysearchtree/README.md) · [R](r/datastructures/binarysearchtree/README.md) |
| `hashtable` | Key/value maps with separate chaining and with open addressing (linear probing, tombstones), resized at a load factor | Fast lookup by key when order does not matter | get/put/remove O(1) expected, O(n) worst | [J](java/datastructures/hashtable/README.md) · [Py](python/datastructures/hashtable/README.md) · [JS](nodejs/datastructures/hashtable/README.md) · [Go](go/datastructures/hashtable/README.md) · [Rs](rust/datastructures/hashtable/README.md) · [R](r/datastructures/hashtable/README.md) |
| `heap` | Binary min-heap and max-heap in an array, and a priority queue of (priority, value) that is FIFO on ties | Repeatedly take the smallest/largest: schedulers, Dijkstra, top-k | push/pop O(log n), peek O(1), heapify O(n) | [J](java/datastructures/heap/README.md) · [Py](python/datastructures/heap/README.md) · [JS](nodejs/datastructures/heap/README.md) · [Go](go/datastructures/heap/README.md) · [Rs](rust/datastructures/heap/README.md) · [R](r/datastructures/heap/README.md) |
| `binarytree` | A binary tree built from a level-order list with nulls: pre/in/post/level order (recursive and iterative), height, size, mirror, lowest common ancestor | Learning tree recursion; parse trees and hierarchies with no ordering rule | traversals O(n), height/size/mirror/LCA O(n) | [J](java/datastructures/binarytree/README.md) · [Py](python/datastructures/binarytree/README.md) · [JS](nodejs/datastructures/binarytree/README.md) · [Go](go/datastructures/binarytree/README.md) · [Rs](rust/datastructures/binarytree/README.md) · [R](r/datastructures/binarytree/README.md) |
| `balancedtree` | Self-balancing BSTs: AVL tree and classic (CLRS) red-black tree | Ordered maps/sets that must stay fast on sorted or adversarial input | insert/delete/search O(log n) worst case | [J](java/datastructures/balancedtree/README.md) · [Py](python/datastructures/balancedtree/README.md) · [JS](nodejs/datastructures/balancedtree/README.md) · [Go](go/datastructures/balancedtree/README.md) · [Rs](rust/datastructures/balancedtree/README.md) · [R](r/datastructures/balancedtree/README.md) |
| `trie` | Prefix tree: insert, search, starts_with, delete, sorted autocomplete, count prefix | Autocomplete, prefix counting, dictionaries of words | O(length of the word) per operation; autocomplete also visits the subtree below the prefix | [J](java/datastructures/trie/README.md) · [Py](python/datastructures/trie/README.md) · [JS](nodejs/datastructures/trie/README.md) · [Go](go/datastructures/trie/README.md) · [Rs](rust/datastructures/trie/README.md) · [R](r/datastructures/trie/README.md) |
| `graph` | Adjacency list and adjacency matrix with the same interface (add_edge, neighbors, has_edge, degree, edges) | List for sparse graphs, matrix for dense graphs or O(1) edge checks | list: has_edge O(deg), space O(V + E); matrix: has_edge O(1), space O(V^2) | [J](java/datastructures/graph/README.md) · [Py](python/datastructures/graph/README.md) · [JS](nodejs/datastructures/graph/README.md) · [Go](go/datastructures/graph/README.md) · [Rs](rust/datastructures/graph/README.md) · [R](r/datastructures/graph/README.md) |
| `disjointset` | Union-find over 0..n-1 with union by rank and path compression | Connectivity questions, Kruskal's MST, grouping equivalent items | find/union O(α(n)) amortised | [J](java/datastructures/disjointset/README.md) · [Py](python/datastructures/disjointset/README.md) · [JS](nodejs/datastructures/disjointset/README.md) · [Go](go/datastructures/disjointset/README.md) · [Rs](rust/datastructures/disjointset/README.md) · [R](r/datastructures/disjointset/README.md) |
| `rangequery` | Segment tree (range sum and range min, point update) and Fenwick tree (prefix sum, point update, range sum) | Many range aggregates over an array that also changes | query/update O(log n), build O(n) | [J](java/datastructures/rangequery/README.md) · [Py](python/datastructures/rangequery/README.md) · [JS](nodejs/datastructures/rangequery/README.md) · [Go](go/datastructures/rangequery/README.md) · [Rs](rust/datastructures/rangequery/README.md) · [R](r/datastructures/rangequery/README.md) |
| `string` | A string builder, and reverse words, anagram check, run-length encoding, longest common prefix | Building text in a loop; warm-up string problems | append amortised O(1); the exercises are O(n) | [J](java/datastructures/string/README.md) · [Py](python/datastructures/string/README.md) · [JS](nodejs/datastructures/string/README.md) · [Go](go/datastructures/string/README.md) · [Rs](rust/datastructures/string/README.md) · [R](r/datastructures/string/README.md) |
| `matrix` | Matrix add, multiply, transpose, rotate 90° clockwise, spiral order, search in a row/column sorted matrix | Grid and linear-algebra style problems | add/transpose/rotate O(rc), multiply O(n^3), sorted search O(r + c) | [J](java/datastructures/matrix/README.md) · [Py](python/datastructures/matrix/README.md) · [JS](nodejs/datastructures/matrix/README.md) · [Go](go/datastructures/matrix/README.md) · [Rs](rust/datastructures/matrix/README.md) · [R](r/datastructures/matrix/README.md) |

Lesson links: J = Java, Py = Python, JS = Node.js, Go, Rs = Rust, R.

## Algorithms (`<language>/algorithms/<category>/<algorithm>/`)

Each category folder has a README that indexes its algorithms:

| Category | Java | Python | Node.js | Go | Rust | R |
|---|---|---|---|---|---|---|
| Sorting: put items in order | [sorting](java/algorithms/sorting/README.md) | [sorting](python/algorithms/sorting/README.md) | [sorting](nodejs/algorithms/sorting/README.md) | [sorting](go/algorithms/sorting/README.md) | [sorting](rust/algorithms/sorting/README.md) | [sorting](r/algorithms/sorting/README.md) |
| Searching: find a value or an answer | [searching](java/algorithms/searching/README.md) | [searching](python/algorithms/searching/README.md) | [searching](nodejs/algorithms/searching/README.md) | [searching](go/algorithms/searching/README.md) | [searching](rust/algorithms/searching/README.md) | [searching](r/algorithms/searching/README.md) |
| Graph traversal: visit the vertices of a graph | [graphtraversal](java/algorithms/graphtraversal/README.md) | [graphtraversal](python/algorithms/graphtraversal/README.md) | [graphtraversal](nodejs/algorithms/graphtraversal/README.md) | [graphtraversal](go/algorithms/graphtraversal/README.md) | [graphtraversal](rust/algorithms/graphtraversal/README.md) | [graphtraversal](r/algorithms/graphtraversal/README.md) |
| Shortest path: cheapest routes in weighted graphs | [shortestpath](java/algorithms/shortestpath/README.md) | [shortestpath](python/algorithms/shortestpath/README.md) | [shortestpath](nodejs/algorithms/shortestpath/README.md) | [shortestpath](go/algorithms/shortestpath/README.md) | [shortestpath](rust/algorithms/shortestpath/README.md) | [shortestpath](r/algorithms/shortestpath/README.md) |
| Minimum spanning tree: connect every vertex at minimum total weight | [minimumspanningtree](java/algorithms/minimumspanningtree/README.md) | [minimumspanningtree](python/algorithms/minimumspanningtree/README.md) | [minimumspanningtree](nodejs/algorithms/minimumspanningtree/README.md) | [minimumspanningtree](go/algorithms/minimumspanningtree/README.md) | [minimumspanningtree](rust/algorithms/minimumspanningtree/README.md) | [minimumspanningtree](r/algorithms/minimumspanningtree/README.md) |
| Graph ordering: order and decompose directed graphs | [graphordering](java/algorithms/graphordering/README.md) | [graphordering](python/algorithms/graphordering/README.md) | [graphordering](nodejs/algorithms/graphordering/README.md) | [graphordering](go/algorithms/graphordering/README.md) | [graphordering](rust/algorithms/graphordering/README.md) | [graphordering](r/algorithms/graphordering/README.md) |
| Dynamic programming: reuse answers to overlapping subproblems | [dynamicprogramming](java/algorithms/dynamicprogramming/README.md) | [dynamicprogramming](python/algorithms/dynamicprogramming/README.md) | [dynamicprogramming](nodejs/algorithms/dynamicprogramming/README.md) | [dynamicprogramming](go/algorithms/dynamicprogramming/README.md) | [dynamicprogramming](rust/algorithms/dynamicprogramming/README.md) | [dynamicprogramming](r/algorithms/dynamicprogramming/README.md) |
| Greedy: take the locally best choice when it is provably safe | [greedy](java/algorithms/greedy/README.md) | [greedy](python/algorithms/greedy/README.md) | [greedy](nodejs/algorithms/greedy/README.md) | [greedy](go/algorithms/greedy/README.md) | [greedy](rust/algorithms/greedy/README.md) | [greedy](r/algorithms/greedy/README.md) |
| Backtracking: explore choices, undo the ones that fail | [backtracking](java/algorithms/backtracking/README.md) | [backtracking](python/algorithms/backtracking/README.md) | [backtracking](nodejs/algorithms/backtracking/README.md) | [backtracking](go/algorithms/backtracking/README.md) | [backtracking](rust/algorithms/backtracking/README.md) | [backtracking](r/algorithms/backtracking/README.md) |
| Divide and conquer: split, solve the parts, combine | [divideandconquer](java/algorithms/divideandconquer/README.md) | [divideandconquer](python/algorithms/divideandconquer/README.md) | [divideandconquer](nodejs/algorithms/divideandconquer/README.md) | [divideandconquer](go/algorithms/divideandconquer/README.md) | [divideandconquer](rust/algorithms/divideandconquer/README.md) | [divideandconquer](r/algorithms/divideandconquer/README.md) |
| Two pointers: two indexes walk the input instead of nested loops | [twopointers](java/algorithms/twopointers/README.md) | [twopointers](python/algorithms/twopointers/README.md) | [twopointers](nodejs/algorithms/twopointers/README.md) | [twopointers](go/algorithms/twopointers/README.md) | [twopointers](rust/algorithms/twopointers/README.md) | [twopointers](r/algorithms/twopointers/README.md) |
| Sliding window: maintain a window over a sequence incrementally | [slidingwindow](java/algorithms/slidingwindow/README.md) | [slidingwindow](python/algorithms/slidingwindow/README.md) | [slidingwindow](nodejs/algorithms/slidingwindow/README.md) | [slidingwindow](go/algorithms/slidingwindow/README.md) | [slidingwindow](rust/algorithms/slidingwindow/README.md) | [slidingwindow](r/algorithms/slidingwindow/README.md) |
| String matching: find a pattern in a text | [stringmatching](java/algorithms/stringmatching/README.md) | [stringmatching](python/algorithms/stringmatching/README.md) | [stringmatching](nodejs/algorithms/stringmatching/README.md) | [stringmatching](go/algorithms/stringmatching/README.md) | [stringmatching](rust/algorithms/stringmatching/README.md) | [stringmatching](r/algorithms/stringmatching/README.md) |
| Bit manipulation: use the bits of an integer directly | [bitmanipulation](java/algorithms/bitmanipulation/README.md) | [bitmanipulation](python/algorithms/bitmanipulation/README.md) | [bitmanipulation](nodejs/algorithms/bitmanipulation/README.md) | [bitmanipulation](go/algorithms/bitmanipulation/README.md) | [bitmanipulation](rust/algorithms/bitmanipulation/README.md) | [bitmanipulation](r/algorithms/bitmanipulation/README.md) |
| Math: number theory building blocks | [math](java/algorithms/math/README.md) | [math](python/algorithms/math/README.md) | [math](nodejs/algorithms/math/README.md) | [math](go/algorithms/math/README.md) | [math](rust/algorithms/math/README.md) | [math](r/algorithms/math/README.md) |

### Sorting (`sorting/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `bubblesort` | Bubble sort: swap neighbours, stop after a clean pass | Teaching; tiny or nearly sorted input | O(n²), best O(n) |
| `selectionsort` | Selection sort: swap the suffix minimum to the front | When writes are expensive (at most n-1 swaps) | O(n²) |
| `insertionsort` | Insertion sort: grow a sorted prefix | Small or nearly sorted arrays; inside hybrid sorts | O(n²), best O(n) |
| `mergesort` | Merge sort: split, sort, merge; stable | Stable sort, linked lists, external sorting | O(n log n) |
| `quicksort` | Quick sort: median-of-three, 3-way partition, O(log n) stack | Fast in-place general-purpose sort | O(n log n) expected, O(n²) worst |
| `heapsort` | Heap sort: max-heap in place | In-place with a guaranteed O(n log n) | O(n log n) |
| `countingsort` | Counting sort: count each value, write in order | Small integer key ranges | O(n + k) |
| `radixsort` | Radix sort: stable LSD digit passes | Integers or fixed-width keys | O(d·(n + b)) |
| `bucketsort` | Bucket sort: equal-width buckets, sort each | Uniformly spread values | O(n) expected, O(n²) worst |
| `shellsort` | Shell sort: gapped insertion sort | Simple in-place sort for medium input | O(n²) worst with the gaps n/2, n/4, …, 1; about O(n^1.5) on random data, best O(n log n) |
| `timsort` | Timsort: natural runs + binary insertion + merges | Real-world data with existing runs (Python, Java objects) | O(n log n), best O(n) |

### Searching (`searching/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `linearsearch` | Linear search: works on unsorted data | Unsorted or tiny data, one-off searches | O(n) |
| `binarysearch` | Binary search: leftmost match, lower bound, rotated arrays | Sorted arrays | O(log n) |
| `jumpsearch` | Jump search: jump in blocks of √n, scan one | Sorted data where stepping back is costly | O(√n) |
| `interpolationsearch` | Interpolation search: probe where the value should be | Sorted, uniformly distributed numbers | O(log log n) expected, O(n) worst |
| `exponentialsearch` | Exponential search: double a bound, then binary search | Unbounded or huge sorted sequences, target near the front | O(log i) |
| `ternarysearch` | Ternary search: peak of a unimodal array | Maximum of a unimodal function or array | O(log n) |
| `binarysearchonanswer` | Binary search on the answer: search where a monotonic predicate flips | Minimise/maximise a value with a yes/no feasibility test | O(log range) checks |

### Graph traversal (`graphtraversal/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `bfs` | Breadth-first search: FIFO, level by level | Fewest-edges paths, level order | O(V + E) |
| `dfs` | Depth-first search: recursive pre-order | Reachability, the basis of many graph algorithms | O(V + E) |
| `cycledetection` | Cycle detection: three-colour DFS (directed), parent edge (undirected) | Deadlock and dependency checks | O(V + E) |
| `connectedcomponents` | Connected components: traverse from every unseen vertex | Grouping, islands, network partitions | O(V + E) |
| `bipartitecheck` | Bipartite check: BFS 2-colouring | Two-team splits, odd-cycle detection | O(V + E) |

### Shortest path (`shortestpath/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `dijkstra` | Dijkstra: binary heap, lazy deletion | One source, non-negative weights | O((V + E) log V) |
| `bellmanford` | Bellman-Ford: relax every edge n-1 times | Negative weights, negative-cycle detection | O(V·E) |
| `floydwarshall` | Floyd-Warshall: all pairs, intermediate vertex k outermost | All pairs on small dense graphs | O(V³) |
| `astar` | A*: Dijkstra guided by a Manhattan heuristic on a grid | One start, one goal, a good distance estimate | O(RC log RC) |

### Minimum spanning tree (`minimumspanningtree/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `kruskal` | Kruskal: sort edges, join trees with union-find | Sparse graphs given as edge lists | O(E log E) |
| `prim` | Prim: grow one tree with a heap | Adjacency lists, growing from one vertex (very dense graphs: the O(V²) array version) | O(E log E) |

### Graph ordering (`graphordering/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `topologicalsortkahn` | Topological sort (Kahn): peel off in-degree 0 vertices | Build and task scheduling; detects cycles | O(V + E) |
| `topologicalsortdfs` | Topological sort (DFS): reverse post-order | Same, when you already have a DFS | O(V + E) |
| `kosaraju` | Kosaraju (SCC): DFS order, then DFS on the transpose | Strongly connected components, simplest version | O(V + E) |
| `tarjan` | Tarjan (SCC): one DFS with low-links and a stack | Strongly connected components in one pass | O(V + E) |

### Dynamic programming (`dynamicprogramming/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `fibonacci` | Fibonacci: memoisation vs tabulation | The first DP example | O(n) |
| `knapsack` | 0/1 knapsack: capacity loop runs downwards | Choose items under a weight budget | O(n·W) |
| `longestcommonsubsequence` | Longest common subsequence: 2-D table over prefixes | Diffs, sequence alignment | O(n·m) |
| `longestincreasingsubsequence` | Longest increasing subsequence: patience sorting | Longest ordered chain in a sequence | length O(n log n), the sequence itself O(n²) |
| `editdistance` | Edit distance: Levenshtein table, rolling rows | Spell checking, fuzzy matching | O(n·m) |
| `coinchange` | Coin change: min over the last coin | Fewest coins, unbounded item choices | O(n·amount) |
| `matrixchainmultiplication` | Matrix chain multiplication: interval DP over split points | Cheapest order for associative operations | O(n³) |

### Greedy (`greedy/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `activityselection` | Activity selection: earliest finish first | Most non-overlapping intervals | O(n log n) |
| `fractionalknapsack` | Fractional knapsack: best value/weight ratio first | Divisible goods under a budget | O(n log n) |
| `huffmancoding` | Huffman coding: merge the two rarest symbols | Optimal prefix-free codes, compression | O(n log n) |
| `jobsequencing` | Job sequencing: latest free slot before the deadline | Unit jobs with deadlines and profits | O(n log n + n·D) |

### Backtracking (`backtracking/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `nqueens` | N-queens: place row by row, prune attacked columns and diagonals | Constraint placement puzzles | O(n!) |
| `sudokusolver` | Sudoku solver: try digits cell by cell, undo on conflict | Constraint satisfaction | O(9^empty) |
| `permutations` | Permutations: choose an unused element, recurse, undo | Enumerating orderings | O(n·n!) |
| `subsets` | Subsets: record the current subset, then extend it with each later element | Enumerating combinations | O(n·2ⁿ) |
| `ratinamaze` | Rat in a maze: DFS over grid moves, unmark on return | All paths through a grid | O(4^(rc)) |

### Divide and conquer (`divideandconquer/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `mergesort` | Merge sort (inversion counting): count split inversions while merging | Measuring how unsorted a sequence is | O(n log n) |
| `quickselect` | Quickselect: partition, recurse into one side | k-th smallest without a full sort | O(n) average, O(n²) worst |
| `closestpair` | Closest pair of points: split by x, check the middle strip | Nearest pair among many points | O(n log n); the Go version re-sorts the strip, O(n log² n) |
| `strassen` | Strassen multiplication: 7 recursive products instead of 8 | Large matrix multiplication | O(n^2.81) |

### Two pointers (`twopointers/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `pairsum` | Pair sum: discard from both ends | Target sum in a sorted array | O(n) |
| `removeduplicates` | Remove duplicates: slow write, fast read | Deduplicate sorted data | O(n) |
| `containerwithmostwater` | Container with most water: move the shorter line | Max area between two lines | O(n) |
| `threesum` | Three sum: sort, fix one, two-pointer the rest | Triplets with a target sum | O(n²) |
| `validpalindrome` | Valid palindrome: inward, skip non-alphanumerics | Palindrome checks on text | O(n) |

### Sliding window (`slidingwindow/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `maxsumsubarray` | Max sum subarray of size k: add the new element, drop the old | Fixed-size window aggregates | O(n) |
| `longestsubstringwithoutrepeats` | Longest substring without repeats: jump the left edge past the repeat | Longest run with distinct items | O(n) |
| `minimumwindowsubstring` | Minimum window substring: grow until valid, shrink while valid | Smallest window covering a multiset | O(n + m) |

### String matching (`stringmatching/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `naive` | Naive search: try every start | Short patterns, the baseline | O(n·m) |
| `kmp` | Knuth-Morris-Pratt: prefix function, never re-read the text | Guaranteed linear search, streams | O(n + m) |
| `rabinkarp` | Rabin-Karp: rolling hash, verify hits | Many patterns, plagiarism detection | O(n + m) expected, O(n·m) worst |
| `zalgorithm` | Z-algorithm: Z-array of pattern + text | Linear matching and prefix analysis | O(n + m) |
| `manacher` | Manacher: mirrored palindrome radii | Longest palindromic substring | O(n) |

### Bit manipulation (`bitmanipulation/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `countsetbits` | Count set bits: n &= n - 1 clears the lowest set bit | Popcount, Hamming weight | O(set bits) |
| `poweroftwo` | Power of two: `n > 0 && (n & (n - 1)) == 0` | Alignment and capacity checks | O(1) |
| `singlenumber` | Single number: XOR cancels the pairs | Find the unpaired element in O(1) space | O(n) |
| `bitmasksubsets` | Bitmask subsets: mask i selects element j when bit j is set | Enumerate subsets of small sets, bitmask DP | O(n·2ⁿ) |

### Math (`math/`)

| Algorithm | What it is | When to use it | Cost |
|---|---|---|---|
| `gcdlcm` | GCD and LCM: Euclid; divide before multiplying | Fractions, periods, scheduling | O(log min(a, b)) |
| `sieve` | Sieve of Eratosthenes: cross out multiples from p² | All primes up to n | O(n log log n) |
| `fastpower` | Fast power: square and multiply | Modular exponentiation, cryptography | O(log e) |
| `modularinverse` | Modular inverse: extended Euclid | Division modulo m | O(log m) |

Graph algorithms take plain inputs: `n` (vertices `0..n-1`), `edges` as `[u, v]` or
`[u, v, w]`, a `directed` flag and a source where they matter. Turning them into adjacency lists
(and other shared graph helpers) is support code in `<language>/algorithms/graphutil/`, not a
lesson.

## Tests

Every language has the same three suites (`make test-unit`, `make test-integration`,
`make test-regression`, or `make test` for all three):

* **Unit:** each lesson alone, including edge cases and error paths.
* **Integration:** lessons checked against each other, for example every sort's output fed to
  the searches, all sorts agreeing, BST / AVL / red-black in-order equal, BFS/DFS/Dijkstra
  agreeing on reachability, Dijkstra vs Bellman-Ford vs Floyd-Warshall, Kruskal vs Prim,
  Kosaraju vs Tarjan, the string searches agreeing, hash tables vs the built-in map, and DP and
  greedy answers checked against brute force on seeded random input.
* **Regression:** the shared JSON fixtures in [`fixtures/regression`](fixtures/regression),
  identical for all six languages, plus named bug tests.

The fixtures are split by area, one file per data-structure topic and one per algorithm category:

* [`fixtures/regression/datastructures/`](fixtures/regression/datastructures) `<topic>.json`
  (15 files; variants are extra keys, e.g. `linkedlist.json` has `cases`, `doubly` and `circular`)
* [`fixtures/regression/algorithms/`](fixtures/regression/algorithms) `<category>.json`
  (15 files, one key per algorithm or contract)

Data-structure fixtures are operation scripts:

```json
{ "name": "LIFO order",
  "ops":      [["push", 1], ["push", 2], ["pop"], ["peek"], ["pop"], ["pop"]],
  "expected": [null,        null,        2,       1,        1,       "error"] }
```

`null` means the operation returns nothing and `"error"` means it must fail. Some cases also
carry constructor `args`, and function-style cases give inputs plus an `expected` value. The exact
behaviour every language must match (names, tie-breaks, error cases) is written down in
[`contracts/datastructures.md`](contracts/datastructures.md),
[`contracts/algorithms-core.md`](contracts/algorithms-core.md) (sorting, searching and the graph
categories) and [`contracts/algorithms-more.md`](contracts/algorithms-more.md) (the other nine
categories). The fixtures are generated by `python3 tools/generate_fixtures.py` (or `make fixtures`
from the repo root) from the reference implementations in
[`../tools/generate_fixtures.py`](../tools/generate_fixtures.py) and
[`../tools/reference/`](../tools/reference); CI regenerates them and fails if the checked-in files
differ.
