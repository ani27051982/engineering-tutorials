# Permutations

List every ordering of a list's elements: `n!` of them.

File: [`permutations.js`](permutations.js) · API: `permutations(items)` → list of lists

## How it works
1. Keep a partial arrangement `current` and a `used[]` flag per **position** of the input.
2. If `current` is full, record a copy.
3. Otherwise, for each position `i` from 0 to n-1 that is not used: mark it, push `items[i]`,
   recurse, then pop and unmark (the undo step of backtracking).

Scanning positions in increasing order produces the permutations in lexicographic order of
their index sequences. For sorted distinct input that is ordinary lexicographic order; for
`[3, 1, 2]` it starts `[3,1,2], [3,2,1], [1,3,2]`. Duplicated values are kept apart
(`[1, 1, 2]` yields 6 lists, some equal).

## Complexity
| | time | space |
|---|---|---|
| generate all | O(n · n!) | O(n) + output O(n · n!) |

## When to use it
- Brute force over orderings for small `n` (n <= 10 or so): tiny TSP instances, assignment,
  checking a greedy rule against every order.
- To skip duplicate results, sort first and skip `items[i]` when it equals `items[i-1]` and
  position `i-1` is unused.
- To iterate without storing everything, use "next permutation" (in-place, O(n) per step).

## Usage
```js
import { permutations } from './permutations.js';

permutations([1, 2, 3]);   // [[1,2,3],[1,3,2],[2,1,3],[2,3,1],[3,1,2],[3,2,1]]
permutations([]);          // [[]]
```

## Common mistakes
- Swap-based generation: correct set, different order (and it reorders the input in place).
- Sorting the input first when the caller expected their own order to drive the output.
- Pushing `current` itself instead of a copy: every result ends up empty.
- Tracking used *values* in a set: duplicates then disappear.

## How to run
`permutations.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/backtracking/permutations/permutations.js
```

## Related lessons
[subsets](../subsets/README.md), [nqueens](../nqueens/README.md).
