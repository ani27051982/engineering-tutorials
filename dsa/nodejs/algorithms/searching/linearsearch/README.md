# Linear search

Check every element from the front until one equals the target.

File: [`linear-search.js`](linear-search.js) · API: `linearSearch(xs, target)` → first index or `-1`

## How it works
1. For `i = 0 .. n-1`: if `xs[i] === target`, return `i`.
2. If the loop ends, the target is absent: return `-1`.

## Complexity
Time O(n) (best O(1) if the target is first), space O(1).

## When to use it
- Unsorted data, or data you search only once (sorting first would cost O(n log n)).
- Tiny arrays, where it beats binary search in practice.
- Searching by a predicate rather than equality (`Array#findIndex` is the built-in form).

## Usage
```js
import { linearSearch } from './linear-search.js';

linearSearch([4, 2, 9, 2], 2);   // 1 (the first match)
linearSearch([4, 2, 9], 7);      // -1
```

## Common mistakes
- Using `==` instead of `===` (`'1' == 1` is true in JavaScript).
- Expecting it to find `NaN`: `NaN === NaN` is false (use `Number.isNaN` if you need that).
- Running it repeatedly over the same large array: sort once and binary search instead.

## How to run
`linear-search.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node algorithms/searching/linearsearch/linear-search.js
```
