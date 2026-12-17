# Bitmask subsets

Enumerate all subsets of `n` elements by counting from 0 to 2^n - 1: bit `i` of the counter says
whether element `i` is in the subset.

File: [`bitmask-subsets.js`](bitmask-subsets.js) · API: `bitmaskSubsets(items)` → list of lists (n <= 20)

## How it works
1. For `mask` from 0 to `2^n - 1`:
2. For each `i`, if `(mask >> i) & 1` is 1, take `items[i]`.
3. Each mask is a different combination of in/out choices, so every subset appears once.

| mask | bits | subset of `[1, 2, 3]` |
|---|---|---|
| 0 | 000 | `[]` |
| 1 | 001 | `[1]` |
| 2 | 010 | `[2]` |
| 3 | 011 | `[1, 2]` |
| 4 | 100 | `[3]` |
| ... | | |
| 7 | 111 | `[1, 2, 3]` |

## Complexity
Time O(n · 2^n), space O(n · 2^n) for the output. Limited to 20 items (about a million subsets).

## When to use it
- Brute force over small sets without recursion; bitmask DP (travelling salesman, assignment) uses
  the same encoding as its state.
- Iterate the subsets *of a mask* with `sub = (sub - 1) & mask`.
- Same subsets, different order: [backtracking subsets](../../backtracking/subsets/README.md).

## Usage
```js
import { bitmaskSubsets } from './bitmask-subsets.js';

bitmaskSubsets([1, 2, 3]);   // [[], [1], [2], [1,2], [3], [1,3], [2,3], [1,2,3]]
bitmaskSubsets([]);          // [[]]
```

## Common mistakes
- Reading bit `n - 1 - i`: the elements come out in reverse order.
- Stopping at `mask < 2^n - 1`: the full set is lost.
- `1 << n` for `n >= 31` in JavaScript overflows 32 bits (another reason for the limit).

## How to run
`bitmask-subsets.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/bitmanipulation/bitmasksubsets/bitmask-subsets.js
```

## Related lessons
[subsets](../../backtracking/subsets/README.md), [countsetbits](../countsetbits/README.md).
