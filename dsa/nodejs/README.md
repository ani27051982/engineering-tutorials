# Data structures and algorithms in Node.js

DSA lessons written in modern JavaScript: ES modules, private class fields,
JSDoc on every public type and function, and **zero dependencies**. Tests use only
Node's built-in runner (`node:test`) and `node:assert/strict`.

The same lessons exist in Java, Python, Go, Rust and R under `../<language>/`,
with identical folder names. All six languages are checked against the shared
fixtures in [`../fixtures/regression`](../fixtures/regression) (see
[`../../CONTRIBUTING.md`](../../CONTRIBUTING.md)).

The repo is growing to 15 data structures and 15 algorithm categories with one
folder per algorithm. Folders marked *coming* exist already as placeholders
(a `README.md` and an `index.js` that exports nothing), so adding a lesson never
requires editing a shared file.

## Layout

```
dsa/nodejs/
├── package.json                  "type": "module", test scripts, no dependencies
├── Makefile                      test-unit / test-integration / test-regression / test
├── index.js                      re-exports datastructures/ and algorithms/ (never edited)
├── datastructures/
│   ├── index.js                  re-exports all 15 topic barrels (never edited)
│   ├── errors.js                 EmptyCollectionError
│   ├── array/                    DynamicArray
│   ├── linkedlist/               singly LinkedList (doubly, circular: coming)
│   ├── stack/                    Stack
│   ├── queue/                    circular-buffer Queue (deque: coming)
│   ├── binarysearchtree/         BinarySearchTree
│   ├── hashtable/                coming
│   ├── heap/                     coming
│   ├── binarytree/               coming
│   ├── balancedtree/             coming
│   ├── trie/                     coming
│   ├── graph/                    coming
│   ├── disjointset/              coming
│   ├── rangequery/               coming
│   ├── string/                   coming
│   └── matrix/                   coming
├── algorithms/
│   ├── index.js                  re-exports all 15 category barrels (never edited)
│   ├── graphutil/                support code: buildAdjacencyList, inDegrees, MinHeap (not re-exported)
│   ├── sorting/                  comparators.js, insertionsort, mergesort, quicksort, heapsort, countingsort
│   │                             (bubblesort, selectionsort, radixsort, bucketsort, shellsort, timsort: coming)
│   ├── searching/                linearsearch, binarysearch, binarysearchonanswer
│   │                             (jumpsearch, interpolationsearch, exponentialsearch, ternarysearch: coming)
│   ├── graphtraversal/           bfs, dfs (cycledetection, connectedcomponents, bipartitecheck: coming)
│   ├── shortestpath/             dijkstra (bellmanford, floydwarshall, astar: coming)
│   ├── minimumspanningtree/      coming: kruskal, prim
│   ├── graphordering/            topologicalsortkahn (topologicalsortdfs, kosaraju, tarjan: coming)
│   ├── dynamicprogramming/       fibonacci, knapsack, longestcommonsubsequence, coinchange
│   │                             (longestincreasingsubsequence, editdistance, matrixchainmultiplication: coming)
│   ├── greedy/                   coming: activityselection, fractionalknapsack, huffmancoding, jobsequencing
│   ├── backtracking/             coming: nqueens, sudokusolver, permutations, subsets, ratinamaze
│   ├── divideandconquer/         coming: mergesort, quickselect, closestpair, strassen
│   ├── twopointers/              pairsum, removeduplicates, containerwithmostwater, validpalindrome (threesum: coming)
│   ├── slidingwindow/            coming: maxsumsubarray, longestsubstringwithoutrepeats, minimumwindowsubstring
│   ├── stringmatching/           coming: naive, kmp, rabinkarp, zalgorithm, manacher
│   ├── bitmanipulation/          coming: countsetbits, poweroftwo, singlenumber, bitmasksubsets
│   └── math/                     coming: gcdlcm, sieve, fastpower, modularinverse
└── tests/
    ├── helpers/                  fixtures.js, sorting-contract.js, random.js (read, don't edit)
    ├── unit/                     mirrors the code tree: one *.test.js per code file, plus barrels.test.js
    │   ├── datastructures/<topic>/<file>.test.js
    │   └── algorithms/<category>/<algorithm>/<file>.test.js   (graphutil: algorithms/graphutil/<file>.test.js)
    ├── integration/              one scenario per file: <area>-<topics>-<scenario>.test.js
    └── regression/               one file per fixture file + datastructures-/algorithms-known-bugs.test.js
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
| Integration | `make test-integration` | `npm run test:integration` | sorting + searching, BST + merge sort, BST + remove duplicates, BFS/DFS/Dijkstra reachability, stack + queue, list + array + merge sort, stack brackets, DP vs brute force |
| Regression | `make test-regression` | `npm run test:regression` | all 10 shared fixture files (one test file each), plus named bug regressions in `datastructures-known-bugs.test.js` and `algorithms-known-bugs.test.js` |
| All | `make test` | `npm test` | everything above |

Run a single file: `node --test tests/unit/datastructures/queue/queue.test.js`.
Filter by name: `node --test --test-name-pattern="wrap" "tests/**/*.test.js"`.

## Adding a lesson

Everything below is additive. The only existing file a lesson edits is the
`index.js` of the category or topic it belongs to (one `export` line).

1. **Code**: `algorithms/<category>/<algorithm>/<kebab-name>.js` (or
   `datastructures/<topic>/<kebab-name>.js`; variants such as a doubly linked
   list are extra files in the same topic folder). JSDoc on every export with
   Big-O; comments explain invariants and the "why".
2. **Barrels**: `algorithms/<category>/<algorithm>/index.js` re-exports the code;
   add `export * from './<algorithm>/index.js';` to `algorithms/<category>/index.js`.
   For a data structure, replace `export {};` in `datastructures/<topic>/index.js`
   with its exports. Exported names must be unique across the whole package
   (`tests/unit/barrels.test.js` fails on a clash, because `export *` would
   silently drop the name).
3. **README**: `README.md` next to the code (what, how step by step, complexity,
   when to use, usage, common mistakes); turn the lesson's *coming* row in the
   category/topic README into a link.
4. **Graph lessons** take plain inputs `(n, edges, directed, source)` and use
   `algorithms/graphutil/adjacency.js` (`buildAdjacencyList`, `inDegrees`,
   `checkVertex`, `UNREACHABLE`) and `algorithms/graphutil/min-heap.js` (`MinHeap`).
   Import `UNREACHABLE` from graphutil, never redefine it.
5. **Unit tests**: mirror the code path,
   `tests/unit/algorithms/<category>/<algorithm>/<kebab-name>.test.js`
   (`tests/unit/datastructures/<topic>/<kebab-name>.test.js`). A sort calls
   `describeSortContract(name, sort, { comparator, stable })` from
   `tests/helpers/sorting-contract.js`, then adds its own cases.
6. **Integration tests**: one scenario per file,
   `tests/integration/<area>-<topics>-<scenario>.test.js`
   (e.g. `algorithms-greedy-huffman-heap.test.js`).
7. **Regression tests**: one file per fixture file,
   `tests/regression/<area>-<name>.test.js`, using `tests/helpers/fixtures.js`:
   - `loadFixture('algorithms/<category>.json')` (path relative to `dsa/fixtures/regression`);
   - `describeOpScriptFixture('datastructures/<topic>.json', () => new MyStructure(), options?)`
     replays operation scripts (`options.expectedErrors` lists the error classes
     that count as `"error"`, default `RangeError` and `EmptyCollectionError`;
     `options.methodNames` overrides op-name mapping), or `runScript(target, ops, options?)` directly;
   - a new sort adds `tests/regression/algorithms-sorting-<algorithm>.test.js`
     calling `describeSortingFixture('<name>', <sort>)`.
   Named bug regressions go in a new file, `<area>-<category-or-topic>-bugs.test.js`.

**Do not edit**: `index.js`, `datastructures/index.js`, `algorithms/index.js`,
`Makefile`, `package.json`, anything in `tests/helpers/`, other lessons'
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
  That is why `fibonacci` stops at n = 78; use `BigInt` beyond it.
- **Recursion depth.** Node's default stack holds roughly 10,000 frames. Quick sort
  recurses only on the smaller side and the BST is fully iterative so neither can
  overflow; `dfs` is recursive on purpose (it is the textbook form).
- **Randomized tests** use a seeded generator (`tests/helpers/random.js`), so any
  failure is reproducible.

## Lessons

| Area | Topic / category | Index | Built so far |
|---|---|---|---|
| Data structures | Dynamic array | [array](datastructures/array/README.md) | DynamicArray: capacity 4, doubling, amortized O(1) push |
| Data structures | Linked list | [linkedlist](datastructures/linkedlist/README.md) | singly linked, head + tail, in-place reverse |
| Data structures | Stack | [stack](datastructures/stack/README.md) | LIFO, O(1) |
| Data structures | Queue | [queue](datastructures/queue/README.md) | circular buffer, unroll on grow |
| Data structures | Binary search tree | [binarysearchtree](datastructures/binarysearchtree/README.md) | successor delete, iterative traversals |
| Data structures | hashtable, heap, binarytree, balancedtree, trie, graph, disjointset, rangequery, string, matrix | see each folder's README | coming |
| Algorithms | Sorting | [sorting](algorithms/sorting/README.md) | insertion, merge, quick, heap, counting |
| Algorithms | Searching | [searching](algorithms/searching/README.md) | linear, binary (leftmost, lower bound, rotated), binary search on the answer (integer sqrt) |
| Algorithms | Graph traversal | [graphtraversal](algorithms/graphtraversal/README.md) | BFS on the tutorial queue, recursive DFS |
| Algorithms | Shortest path | [shortestpath](algorithms/shortestpath/README.md) | Dijkstra (binary heap) |
| Algorithms | Graph ordering | [graphordering](algorithms/graphordering/README.md) | Kahn's topological sort |
| Algorithms | Dynamic programming | [dynamicprogramming](algorithms/dynamicprogramming/README.md) | Fibonacci x2, coin change, LCS, 0/1 knapsack |
| Algorithms | Two pointers | [twopointers](algorithms/twopointers/README.md) | pair sum, remove duplicates, valid palindrome, container with most water |
| Algorithms | minimumspanningtree, greedy, backtracking, divideandconquer, slidingwindow, stringmatching, bitmanipulation, math | see each folder's README | coming |
| Support | Graph utilities | [graphutil](algorithms/graphutil/README.md) | adjacency lists from `(n, edges, directed)`, MinHeap |

## Quick start

```js
import { Queue, BinarySearchTree, quickSort, bfs, dijkstra } from './index.js';

quickSort([5, 3, 9, 1]);                              // [1, 3, 5, 9]
BinarySearchTree.from([5, 3, 9]).inorder();           // [3, 5, 9]
bfs(3, [[0, 1], [1, 2]], false, 0);                   // [0, 1, 2]
dijkstra(3, [[0, 1, 4], [1, 2, 1]], true, 0);         // [0, 4, 5]
```
