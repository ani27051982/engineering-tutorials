# Data structures and algorithms in Node.js

Ten DSA lessons written in modern JavaScript: ES modules, private class fields,
JSDoc on every public type and function, and **zero dependencies**. Tests use only
Node's built-in runner (`node:test`) and `node:assert/strict`.

The same lessons exist in Java, Python, Go, Rust and R under `../<language>/`,
with identical folder names. All six languages are checked against the shared
fixtures in [`../fixtures/regression`](../fixtures/regression) (see
[`../../CONTRIBUTING.md`](../../CONTRIBUTING.md)).

## Layout

```
dsa/nodejs/
├── package.json             "type": "module", test scripts, no dependencies
├── Makefile                 test-unit / test-integration / test-regression / test
├── index.js                 re-exports everything
├── datastructures/
│   ├── errors.js            EmptyCollectionError
│   ├── index.js
│   ├── array/               dynamic-array.js      + README.md
│   ├── linkedlist/          linked-list.js        + README.md
│   ├── stack/               stack.js              + README.md
│   ├── queue/               queue.js              + README.md
│   └── binarysearchtree/    binary-search-tree.js + README.md
├── algorithms/
│   ├── index.js
│   ├── sorting/             sorting.js            + README.md
│   ├── searching/           searching.js          + README.md
│   ├── graph/               graph.js, min-heap.js + README.md
│   ├── dynamicprogramming/  dynamic-programming.js + README.md
│   └── twopointers/         two-pointers.js       + README.md
└── tests/
    ├── helpers/             fixtures.js (fixture loader, op-script runner), random.js (seeded PRNG)
    ├── unit/                one *.test.js per topic
    ├── integration/         topics used together
    └── regression/          shared JSON fixtures + named bug regressions
```

## Prerequisites
- Node.js 22 or newer (`node --version`). Nothing to install: there is no `npm install` step.
- `make` (optional; the npm scripts do the same thing).

## Running the tests

| Kind | make | npm | What it covers |
|---|---|---|---|
| Unit | `make test-unit` | `npm run test:unit` | each topic alone, edge cases and errors |
| Integration | `make test-integration` | `npm run test:integration` | sorting + searching, BST + sorting + two pointers, graph + queue, stack + queue + list + array, DP vs brute force |
| Regression | `make test-regression` | `npm run test:regression` | all 10 shared fixture files, plus named bug regressions in `known-bugs.test.js` |
| All | `make test` | `npm test` | everything above |

Run a single file: `node --test tests/unit/queue.test.js`.
Filter by name: `node --test --test-name-pattern="wrap" "tests/**/*.test.js"`.

## Node.js notes
- **Quoted globs.** The Makefile runs `node --test "tests/unit/*.test.js"`. On Node 22
  a bare directory argument (`node --test tests/unit/`) is treated as a file and fails;
  the quoted glob is expanded by Node itself, so it works the same in every shell.
- **ESM only.** `"type": "module"` in `package.json`; imports include the `.js` extension.
- **File names** are kebab-case (`dynamic-array.js`); folder names follow the repo-wide
  lower-case convention (`binarysearchtree`). Methods are camelCase: the fixture op
  `index_of` is called as `indexOf` (the regression runner converts the names).
- **Errors.** Bad indices and invalid arguments throw the built-in `RangeError`;
  operations on an empty collection throw `EmptyCollectionError`
  ([`datastructures/errors.js`](datastructures/errors.js)). The regression runner maps
  exactly those two to the fixture value `"error"` and re-throws anything else, so a
  real bug (a `TypeError`, say) can never pass as an "expected error".
- **Private fields** (`#size`) enforce invariants: callers cannot corrupt the internals.
- **Numbers.** JavaScript numbers are 64-bit floats, exact for integers up to 2^53 - 1.
  That is why `fibonacci` stops at n = 78; use `BigInt` beyond it.
- **Recursion depth.** Node's default stack holds roughly 10,000 frames. Quick sort
  recurses only on the smaller side and the BST is fully iterative so neither can
  overflow; `Graph#dfs` is recursive on purpose (it is the textbook form).
- **Randomized tests** use a seeded generator (`tests/helpers/random.js`), so any
  failure is reproducible.

## Topics

| Area | Topic | Code | Lesson | Highlights |
|---|---|---|---|---|
| Data structures | Dynamic array | [dynamic-array.js](datastructures/array/dynamic-array.js) | [README](datastructures/array/README.md) | capacity 4, doubling, amortized O(1) push |
| Data structures | Linked list | [linked-list.js](datastructures/linkedlist/linked-list.js) | [README](datastructures/linkedlist/README.md) | head + tail pointers, in-place reverse |
| Data structures | Stack | [stack.js](datastructures/stack/stack.js) | [README](datastructures/stack/README.md) | LIFO, O(1) |
| Data structures | Queue | [queue.js](datastructures/queue/queue.js) | [README](datastructures/queue/README.md) | circular buffer, unroll on grow |
| Data structures | Binary search tree | [binary-search-tree.js](datastructures/binarysearchtree/binary-search-tree.js) | [README](datastructures/binarysearchtree/README.md) | successor delete, iterative traversals |
| Algorithms | Sorting | [sorting.js](algorithms/sorting/sorting.js) | [README](algorithms/sorting/README.md) | insertion, merge, quick, heap, counting |
| Algorithms | Searching | [searching.js](algorithms/searching/searching.js) | [README](algorithms/searching/README.md) | linear, leftmost binary, lower bound, rotated, integer sqrt |
| Algorithms | Graph | [graph.js](algorithms/graph/graph.js) | [README](algorithms/graph/README.md) | BFS on the tutorial queue, DFS, Dijkstra, Kahn |
| Algorithms | Dynamic programming | [dynamic-programming.js](algorithms/dynamicprogramming/dynamic-programming.js) | [README](algorithms/dynamicprogramming/README.md) | Fibonacci x2, coin change, LCS, 0/1 knapsack |
| Algorithms | Two pointers | [two-pointers.js](algorithms/twopointers/two-pointers.js) | [README](algorithms/twopointers/README.md) | pair sum, dedupe, palindrome, max area, merge |

## Quick start

```js
import { Queue, BinarySearchTree, quickSort, Graph } from './index.js';

quickSort([5, 3, 9, 1]);                           // [1, 3, 5, 9]
BinarySearchTree.from([5, 3, 9]).inorder();        // [3, 5, 9]
Graph.fromEdges(3, [[0, 1], [1, 2]]).bfs(0);       // [0, 1, 2]
```
