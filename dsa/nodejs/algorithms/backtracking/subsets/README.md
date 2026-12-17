# Subsets (power set)

List every subset of a list: `2^n` of them, including the empty set and the full list.

File: [`subsets.js`](subsets.js) · API: `subsets(items)` → list of lists

## How it works
1. `go(start)` first records a copy of the current subset: every node of the search tree is a
   valid subset, not only the leaves.
2. Then, for each index `i` from `start` to n-1: add `items[i]`, recurse with `go(i + 1)`,
   remove it again.
3. Because only indices after the last one used can be added, no subset is produced twice and
   elements keep their input order.

`[1, 2, 3]` → `[], [1], [1,2], [1,2,3], [1,3], [2], [2,3], [3]` (pre-order of the tree).

## Complexity
| | time | space |
|---|---|---|
| generate all | O(n · 2^n) | O(n) + output |

## When to use it
- Brute force over choices for small `n` (n <= 20): subset sum, feature selection, checking
  a DP against every combination.
- Add a pruning test before recursing (e.g. "sum already too big") to turn it into a real
  backtracking search.
- Same set in a different order: [bitmasksubsets](../../bitmanipulation/bitmasksubsets/README.md)
  (mask order). For "choose k" stop recursing at size k.

## Usage
```js
import { subsets } from './subsets.js';

subsets([1, 2, 3]);   // [[], [1], [1,2], [1,2,3], [1,3], [2], [2,3], [3]]
subsets([]);          // [[]]
```

## Common mistakes
- Recording only at the leaves of an include/exclude tree: the same set, but in another order.
- Pushing the live `current` array instead of a copy.
- Recursing with `go(start + 1)` instead of `go(i + 1)`: produces repeated and out-of-order subsets.

## How to run
`subsets.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/backtracking/subsets/subsets.js
```

## Related lessons
[bitmasksubsets](../../bitmanipulation/bitmasksubsets/README.md), [permutations](../permutations/README.md).
