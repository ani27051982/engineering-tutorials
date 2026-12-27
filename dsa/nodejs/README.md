# Data structures and algorithms in Node.js

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nodejs--dsa-nodejs.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nodejs.yml)

DSA lessons written in modern JavaScript: ES modules, private class fields,
JSDoc on every public type and function, and **zero dependencies**. Tests use only
Node's built-in runner (`node:test`) and `node:assert/strict`.

The same lessons exist in Java, Python, Go, Rust and R under `../<language>/`,
with identical folder names. All six languages are checked against the shared
fixtures in [`../fixtures/regression`](../fixtures/regression) (see
[`../../CONTRIBUTING.md`](../../CONTRIBUTING.md)).

There are 15 data-structure topics and 15 algorithm categories (74 algorithms),
one folder per algorithm. Every topic, category and algorithm folder has its own
`index.js` barrel and `README.md`, so adding a lesson never requires editing a
shared file beyond its own category or topic barrel.

## Layout

```
dsa/nodejs/
├── package.json                  "type": "module", test scripts, no dependencies
├── Makefile                      test-unit / test-integration / test-regression / test; run / run-all (demos)
├── index.js                      re-exports datastructures/ and algorithms/ (never edited)
├── datastructures/
│   ├── index.js                  re-exports all 15 topic barrels (never edited)
│   ├── errors.js                 EmptyCollectionError
│   ├── array/                    DynamicArray
│   ├── linkedlist/               CircularLinkedList, DoublyLinkedList, LinkedList
│   ├── stack/                    Stack
│   ├── queue/                    Deque, Queue
│   ├── binarysearchtree/         BinarySearchTree
│   ├── hashtable/                ChainingHashTable, LinearProbingHashTable
│   ├── heap/                     BinaryHeap, BinaryMinHeap, BinaryMaxHeap, PriorityQueue
│   ├── binarytree/               BinaryTree
│   ├── balancedtree/             AvlTree, RedBlackTree
│   ├── trie/                     Trie
│   ├── graph/                    AdjacencyListGraph, AdjacencyMatrixGraph
│   ├── disjointset/              DisjointSet
│   ├── rangequery/               FenwickTree, SegmentTree
│   ├── string/                   StringBuilder; reverseWords, isAnagram, rleEncode/rleDecode, ...
│   └── matrix/                   Matrix
├── algorithms/
│   ├── index.js                  re-exports all 15 category barrels (never edited)
│   ├── graphutil/                support code (not re-exported): buildAdjacencyList, inDegrees,
│   │                             MinHeap, UnionFind, normaliseGroups/normaliseEdges
│   ├── sorting/                  comparators.js, bubblesort, selectionsort, insertionsort,
│   │                             mergesort, quicksort, heapsort, countingsort, radixsort,
│   │                             bucketsort, shellsort, timsort
│   ├── searching/                linearsearch, binarysearch, jumpsearch, interpolationsearch,
│   │                             exponentialsearch, ternarysearch, binarysearchonanswer
│   ├── graphtraversal/           bfs, dfs, cycledetection, connectedcomponents, bipartitecheck
│   ├── shortestpath/             dijkstra, bellmanford, floydwarshall, astar
│   ├── minimumspanningtree/      kruskal, prim
│   ├── graphordering/            topologicalsortkahn, topologicalsortdfs, kosaraju, tarjan
│   ├── dynamicprogramming/       fibonacci, knapsack, longestcommonsubsequence,
│   │                             longestincreasingsubsequence, editdistance, coinchange,
│   │                             matrixchainmultiplication
│   ├── greedy/                   activityselection, fractionalknapsack, huffmancoding,
│   │                             jobsequencing
│   ├── backtracking/             nqueens, sudokusolver, permutations, subsets, ratinamaze
│   ├── divideandconquer/         mergesort, quickselect, closestpair, strassen
│   ├── twopointers/              pairsum, removeduplicates, containerwithmostwater, threesum,
│   │                             validpalindrome
│   ├── slidingwindow/            maxsumsubarray, longestsubstringwithoutrepeats,
│   │                             minimumwindowsubstring
│   ├── stringmatching/           naive, kmp, rabinkarp, zalgorithm, manacher
│   ├── bitmanipulation/          countsetbits, poweroftwo, singlenumber, bitmasksubsets
│   └── math/                     gcdlcm, sieve, fastpower, modularinverse
└── tests/
    ├── helpers/                  fixtures.js, sorting-contract.js, random.js, core-outcome.js,
    │                             core-random-graph.js (read, don't edit)
    ├── unit/                     mirrors the code tree: one *.test.js per code file, plus barrels.test.js
    │                             and main-programs.test.js (runs every lesson's demo)
    │   ├── datastructures/<topic>/<file>.test.js
    │   └── algorithms/<category>/<algorithm>/<file>.test.js   (graphutil: algorithms/graphutil/<file>.test.js)
    ├── integration/              one scenario per file: <area>-<topics>-<scenario>.test.js
    └── regression/               one file per fixture file or key + <area>-<topic>-bugs.test.js;
                                  support/datastructures-ds-fixtures.js (keyed scripts, function cases)
```

Each algorithm folder holds its code (`kebab-case.js`), an `index.js` that
re-exports it and a `README.md` (what it is, how it works step by step,
complexity, when to use it, usage, common mistakes). Each category and topic
folder has an `index.js` barrel and a `README.md` index.

## Prerequisites
- Node.js 22 or newer (`node --version`). Nothing to install: there is no `npm install` step.
- `make` (optional; the npm scripts do the same thing).

## Running the tests

| Kind | make | npm | What it covers |
|---|---|---|---|
| Unit | `make test-unit` | `npm run test:unit` | each lesson alone, edge cases and errors; barrel wiring and export-name clashes |
| Integration | `make test-integration` | `npm run test:integration` | one scenario per file, e.g. all sorts agree, sorted searches agree, BST / balanced trees / merge sort / remove duplicates, BFS/DFS/Dijkstra reachability, the three shortest-path algorithms agree, Kruskal vs Prim, Kosaraju vs Tarjan, disjoint set vs graph components, hash tables vs `Map`, heap vs heap sort, range queries and DP vs brute force, string searches agree, Strassen vs naive, stack + queue |
| Regression | `make test-regression` | `npm run test:regression` | every shared fixture file under `../fixtures/regression/{datastructures,algorithms}/` (at least one test file each; the graph lessons replay `graphtraversal.json`, `shortestpath.json`, `minimumspanningtree.json`, `graphordering.json`), plus named bug regressions in `*-bugs.test.js` and the two `*-known-bugs.test.js` files |
| All | `make test` | `npm test` | everything above |

Run a single file: `node --test tests/unit/datastructures/queue/queue.test.js`.
Filter by name: `node --test --test-name-pattern="wrap" "tests/**/*.test.js"`.

## Running the lessons

Every lesson folder has one code file that ends with a `main()` demo: it builds the lesson's
object or calls its algorithm on a small input and prints one line per step, including an edge
case and a caught error. Run it directly with Node (from this folder):

```bash
cd dsa/nodejs
node datastructures/array/dynamic-array.js
node algorithms/sorting/mergesort/merge-sort.js
```

`make run FILE=<path>` does the same. `make run-all` runs every demo in turn (printing
`==> <file>` before each) and stops at the first failure. The demo only runs when the file is
the entry point, thanks to the last line of the file,
`if (process.argv[1] === import.meta.filename) main();` (Node 20.11+), so importing a lesson
(the tests, `index.js`) prints nothing. In folders with variants the demo lives in the main file
and loads the others with `await import()` (e.g. `linked-list.js` also shows the doubly linked and
circular lists). Each lesson README has a "How to run" section with the exact command;
`tests/unit/main-programs.test.js` runs every demo as part of `make test-unit`.

## Adding a lesson

Everything below is additive. The only existing file a lesson edits is the
`index.js` of the category or topic it belongs to (one `export` line).

1. **Code**: `algorithms/<category>/<algorithm>/<kebab-name>.js` (or
   `datastructures/<topic>/<kebab-name>.js`; variants such as a doubly linked
   list are extra files in the same topic folder). JSDoc on every export with
   Big-O; comments explain invariants and the "why".
2. **Barrels**: `algorithms/<category>/<algorithm>/index.js` re-exports the code;
   add `export * from './<algorithm>/index.js';` to `algorithms/<category>/index.js`.
   For a data structure (or a variant), add its exports to
   `datastructures/<topic>/index.js`. Exported names must be unique across the whole package
   (`tests/unit/barrels.test.js` fails on a clash, because `export *` would
   silently drop the name).
3. **README**: `README.md` next to the code (what, how step by step, complexity,
   when to use, usage, common mistakes, how to run); add a linked row to the
   category/topic README.
4. **Demo**: give the main code file a `main()` (JSDoc saying what it shows and how to run
   it) at the end, followed by the guard `if (process.argv[1] === import.meta.filename) main();`.
   Use the lesson's public API on a small input: the main operations, one edge case and one
   caught error. Exactly one file per lesson folder has the guard;
   `tests/unit/main-programs.test.js` and `make run-all` find it automatically.
5. **Graph lessons** take plain inputs `(n, edges, directed, source)` and use
   `algorithms/graphutil/adjacency.js` (`buildAdjacencyList`, `inDegrees`,
   `checkVertex`, `UNREACHABLE`), `min-heap.js` (`MinHeap`), `union-find.js`
   (`UnionFind`, used by Kruskal) and `groups.js` (`normaliseGroups`,
   `normaliseEdges`: canonical order for components and edge lists).
   Import `UNREACHABLE` from graphutil, never redefine it.
6. **Unit tests**: mirror the code path,
   `tests/unit/algorithms/<category>/<algorithm>/<kebab-name>.test.js`
   (`tests/unit/datastructures/<topic>/<kebab-name>.test.js`). A sort calls
   `describeSortContract(name, sort, { comparator, stable })` from
   `tests/helpers/sorting-contract.js`, then adds its own cases.
7. **Integration tests**: one scenario per file,
   `tests/integration/<area>-<topics>-<scenario>.test.js`
   (e.g. `algorithms-greedy-huffman-heap.test.js`).
8. **Regression tests**: one file per fixture file,
   `tests/regression/<area>-<name>.test.js` (a new key in an existing file gets
   its own `<area>-<name>-<algorithm>.test.js`), using `tests/helpers/fixtures.js`:
   - `loadFixture('algorithms/<category>.json')` (path relative to `dsa/fixtures/regression`);
   - `describeOpScriptFixture('datastructures/<topic>.json', () => new MyStructure(), options?)`
     replays operation scripts (`options.expectedErrors` lists the error classes
     that count as `"error"`, default `RangeError` and `EmptyCollectionError`;
     `options.methodNames` overrides op-name mapping), or `runScript(target, ops, options?)` directly;
   - a new sort adds `tests/regression/algorithms-sorting-<algorithm>.test.js`
     calling `describeSortingFixture('<name>', <sort>)`;
   - `tests/regression/support/datastructures-ds-fixtures.js` adds
     `describeKeyedOpScripts(path, key, create)` for keys other than `cases`
     (constructor `args` included), `describeFunctionCases(path, key, call)` and
     `resultOrError(fn)`; `tests/helpers/core-outcome.js` (`coreOutcome`) and
     `core-random-graph.js` (`coreRandomEdges`) serve the sorting, searching and
     graph lessons.
   Named bug regressions go in a new file, `<area>-<category-or-topic>-bugs.test.js`.

**Do not edit**: `index.js`, `datastructures/index.js`, `algorithms/index.js`,
`Makefile`, `package.json`, anything in `tests/helpers/` or
`tests/regression/support/`, `algorithms/graphutil/`, other lessons'
folders and test files, and `tests/regression/algorithms-sorting.test.js`
(its table lists only the original five sorts). The test globs
(`tests/<suite>/**/*.test.js`) pick up new files at any depth.

## Node.js notes
- **Quoted globs.** The Makefile runs `node --test "tests/unit/**/*.test.js"`. On Node 22
  a bare directory argument (`node --test tests/unit/`) is treated as a file and fails;
  the quoted glob is expanded by Node itself, so it works the same in every shell.
- **ESM only.** `"type": "module"` in `package.json`; imports include the `.js` extension.
- **File names** are kebab-case (`dynamic-array.js`); folder names follow the repo-wide
  lower-case convention (`binarysearchtree`). Methods are camelCase: the fixture op
  `index_of` is called as `indexOf` (the regression runner converts the names).
- **Errors.** Bad indices and invalid arguments throw the built-in `RangeError`;
  operations on an empty collection throw `EmptyCollectionError`
  ([`datastructures/errors.js`](datastructures/errors.js)). The regression runner maps
  exactly those two (unless told otherwise) to the fixture value `"error"` and
  re-throws anything else, so a real bug (a `TypeError`, say) can never pass as an
  "expected error".
- **Private fields** (`#size`) enforce invariants: callers cannot corrupt the internals.
- **Numbers.** JavaScript numbers are 64-bit floats, exact for integers up to 2^53 - 1.
  Past that a sum or product is rounded without a warning. That is why `fibonacci` stops at
  n = 78 and why `knapsack`, `matrixChain` and `strassen` throw a `RangeError` instead of
  returning a rounded number. Elsewhere keep inputs small enough that every sum and product a
  lesson forms stays below 2^53, or use `BigInt`.
- **Recursion depth.** Node's default stack holds roughly 10,000 frames. Quick sort
  recurses only on the smaller side and the BST is fully iterative so neither can
  overflow; `dfs` is recursive on purpose (it is the textbook form).
- **Randomized tests** use a seeded generator (`tests/helpers/random.js`), so any
  failure is reproducible.

## Lessons
| Area | Topic / category | Index | Lessons |
|---|---|---|---|
| Data structures | Dynamic array | [array](datastructures/array/README.md) | `DynamicArray`: doubling gives amortised O(1) push |
| Data structures | Linked lists | [linkedlist](datastructures/linkedlist/README.md) | `CircularLinkedList`, `DoublyLinkedList`, `LinkedList`: head + tail pointers, in-place reverse; doubly and circular variants |
| Data structures | Stack | [stack](datastructures/stack/README.md) | `Stack`: LIFO on the end of an array |
| Data structures | Queue and deque | [queue](datastructures/queue/README.md) | `Deque`, `Queue`: ring buffer, unroll on grow; deque adds both ends |
| Data structures | Binary search tree | [binarysearchtree](datastructures/binarysearchtree/README.md) | `BinarySearchTree`: BST property, successor delete |
| Data structures | Hash tables | [hashtable](datastructures/hashtable/README.md) | `ChainingHashTable`, `LinearProbingHashTable`: separate chaining and linear probing, resize at a load factor |
| Data structures | Heaps and priority queue | [heap](datastructures/heap/README.md) | `BinaryHeap`, `BinaryMinHeap`, `BinaryMaxHeap`, `PriorityQueue`: sift up / sift down in an array; FIFO tie-break |
| Data structures | Binary tree | [binarytree](datastructures/binarytree/README.md) | `BinaryTree`: build from level order; recursive and iterative traversals |
| Data structures | Balanced trees | [balancedtree](datastructures/balancedtree/README.md) | `AvlTree`, `RedBlackTree`: AVL rotations and CLRS red-black fix-ups |
| Data structures | Trie | [trie](datastructures/trie/README.md) | `Trie`: one node per prefix character |
| Data structures | Graph | [graph](datastructures/graph/README.md) | `AdjacencyListGraph`, `AdjacencyMatrixGraph`: adjacency list vs adjacency matrix behind one interface |
| Data structures | Disjoint set (union-find) | [disjointset](datastructures/disjointset/README.md) | `DisjointSet`: union by rank + path compression |
| Data structures | Range queries | [rangequery](datastructures/rangequery/README.md) | `FenwickTree`, `SegmentTree`: segment tree and Fenwick tree |
| Data structures | Strings | [string](datastructures/string/README.md) | `StringBuilder`, `reverseWords`, `isAnagram`, `rleEncode`, `rleDecode`, `longestCommonPrefix`: builder plus classic string exercises |
| Data structures | Matrix | [matrix](datastructures/matrix/README.md) | `Matrix`: row-major grids: arithmetic, rotation, spiral, sorted search |
| Algorithms | Sorting | [sorting](algorithms/sorting/README.md) | [bubblesort](algorithms/sorting/bubblesort/README.md), [selectionsort](algorithms/sorting/selectionsort/README.md), [insertionsort](algorithms/sorting/insertionsort/README.md), [mergesort](algorithms/sorting/mergesort/README.md), [quicksort](algorithms/sorting/quicksort/README.md), [heapsort](algorithms/sorting/heapsort/README.md), [countingsort](algorithms/sorting/countingsort/README.md), [radixsort](algorithms/sorting/radixsort/README.md), [bucketsort](algorithms/sorting/bucketsort/README.md), [shellsort](algorithms/sorting/shellsort/README.md), [timsort](algorithms/sorting/timsort/README.md) |
| Algorithms | Searching | [searching](algorithms/searching/README.md) | [linearsearch](algorithms/searching/linearsearch/README.md), [binarysearch](algorithms/searching/binarysearch/README.md), [jumpsearch](algorithms/searching/jumpsearch/README.md), [interpolationsearch](algorithms/searching/interpolationsearch/README.md), [exponentialsearch](algorithms/searching/exponentialsearch/README.md), [ternarysearch](algorithms/searching/ternarysearch/README.md), [binarysearchonanswer](algorithms/searching/binarysearchonanswer/README.md) |
| Algorithms | Graph traversal | [graphtraversal](algorithms/graphtraversal/README.md) | [bfs](algorithms/graphtraversal/bfs/README.md), [dfs](algorithms/graphtraversal/dfs/README.md), [cycledetection](algorithms/graphtraversal/cycledetection/README.md), [connectedcomponents](algorithms/graphtraversal/connectedcomponents/README.md), [bipartitecheck](algorithms/graphtraversal/bipartitecheck/README.md) |
| Algorithms | Shortest path | [shortestpath](algorithms/shortestpath/README.md) | [dijkstra](algorithms/shortestpath/dijkstra/README.md), [bellmanford](algorithms/shortestpath/bellmanford/README.md), [floydwarshall](algorithms/shortestpath/floydwarshall/README.md), [astar](algorithms/shortestpath/astar/README.md) |
| Algorithms | Minimum spanning tree | [minimumspanningtree](algorithms/minimumspanningtree/README.md) | [kruskal](algorithms/minimumspanningtree/kruskal/README.md), [prim](algorithms/minimumspanningtree/prim/README.md) |
| Algorithms | Graph ordering | [graphordering](algorithms/graphordering/README.md) | [topologicalsortkahn](algorithms/graphordering/topologicalsortkahn/README.md), [topologicalsortdfs](algorithms/graphordering/topologicalsortdfs/README.md), [kosaraju](algorithms/graphordering/kosaraju/README.md), [tarjan](algorithms/graphordering/tarjan/README.md) |
| Algorithms | Dynamic programming | [dynamicprogramming](algorithms/dynamicprogramming/README.md) | [fibonacci](algorithms/dynamicprogramming/fibonacci/README.md), [knapsack](algorithms/dynamicprogramming/knapsack/README.md), [longestcommonsubsequence](algorithms/dynamicprogramming/longestcommonsubsequence/README.md), [longestincreasingsubsequence](algorithms/dynamicprogramming/longestincreasingsubsequence/README.md), [editdistance](algorithms/dynamicprogramming/editdistance/README.md), [coinchange](algorithms/dynamicprogramming/coinchange/README.md), [matrixchainmultiplication](algorithms/dynamicprogramming/matrixchainmultiplication/README.md) |
| Algorithms | Greedy | [greedy](algorithms/greedy/README.md) | [activityselection](algorithms/greedy/activityselection/README.md), [fractionalknapsack](algorithms/greedy/fractionalknapsack/README.md), [huffmancoding](algorithms/greedy/huffmancoding/README.md), [jobsequencing](algorithms/greedy/jobsequencing/README.md) |
| Algorithms | Backtracking | [backtracking](algorithms/backtracking/README.md) | [nqueens](algorithms/backtracking/nqueens/README.md), [sudokusolver](algorithms/backtracking/sudokusolver/README.md), [permutations](algorithms/backtracking/permutations/README.md), [subsets](algorithms/backtracking/subsets/README.md), [ratinamaze](algorithms/backtracking/ratinamaze/README.md) |
| Algorithms | Divide and conquer | [divideandconquer](algorithms/divideandconquer/README.md) | [mergesort](algorithms/divideandconquer/mergesort/README.md), [quickselect](algorithms/divideandconquer/quickselect/README.md), [closestpair](algorithms/divideandconquer/closestpair/README.md), [strassen](algorithms/divideandconquer/strassen/README.md) |
| Algorithms | Two pointers | [twopointers](algorithms/twopointers/README.md) | [pairsum](algorithms/twopointers/pairsum/README.md), [removeduplicates](algorithms/twopointers/removeduplicates/README.md), [containerwithmostwater](algorithms/twopointers/containerwithmostwater/README.md), [threesum](algorithms/twopointers/threesum/README.md), [validpalindrome](algorithms/twopointers/validpalindrome/README.md) |
| Algorithms | Sliding window | [slidingwindow](algorithms/slidingwindow/README.md) | [maxsumsubarray](algorithms/slidingwindow/maxsumsubarray/README.md), [longestsubstringwithoutrepeats](algorithms/slidingwindow/longestsubstringwithoutrepeats/README.md), [minimumwindowsubstring](algorithms/slidingwindow/minimumwindowsubstring/README.md) |
| Algorithms | String matching | [stringmatching](algorithms/stringmatching/README.md) | [naive](algorithms/stringmatching/naive/README.md), [kmp](algorithms/stringmatching/kmp/README.md), [rabinkarp](algorithms/stringmatching/rabinkarp/README.md), [zalgorithm](algorithms/stringmatching/zalgorithm/README.md), [manacher](algorithms/stringmatching/manacher/README.md) |
| Algorithms | Bit manipulation | [bitmanipulation](algorithms/bitmanipulation/README.md) | [countsetbits](algorithms/bitmanipulation/countsetbits/README.md), [poweroftwo](algorithms/bitmanipulation/poweroftwo/README.md), [singlenumber](algorithms/bitmanipulation/singlenumber/README.md), [bitmasksubsets](algorithms/bitmanipulation/bitmasksubsets/README.md) |
| Algorithms | Math | [math](algorithms/math/README.md) | [gcdlcm](algorithms/math/gcdlcm/README.md), [sieve](algorithms/math/sieve/README.md), [fastpower](algorithms/math/fastpower/README.md), [modularinverse](algorithms/math/modularinverse/README.md) |
| Support | Graph utilities | [graphutil](algorithms/graphutil/README.md) | adjacency lists from `(n, edges, directed)`, MinHeap, UnionFind, group normalisers |

## Quick start

```js
import { Queue, BinarySearchTree, quickSort, bfs, dijkstra } from './index.js';

quickSort([5, 3, 9, 1]);                              // [1, 3, 5, 9]
BinarySearchTree.from([5, 3, 9]).inorder();           // [3, 5, 9]
bfs(3, [[0, 1], [1, 2]], false, 0);                   // [0, 1, 2]
dijkstra(3, [[0, 1, 4], [1, 2, 1]], true, 0);         // [0, 4, 5]
```
