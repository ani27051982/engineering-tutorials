# Two pointers

Two indices walk through an array, either from both ends toward each other or
one slow and one fast. Each step discards possibilities that provably cannot be
the answer, turning many O(n^2) "check every pair" problems into one O(n) pass.

File: [`two-pointers.js`](two-pointers.js)

| Function | Pattern | Time | Space |
|---|---|---|---|
| `pairSum(sorted, target)` | opposite ends; `[i, j]` or `[]` | O(n) | O(1) |
| `removeDuplicates(sorted)` | slow/fast; returns a new array | O(n) | O(n) result |
| `isPalindrome(text)` | opposite ends, skip non ASCII-alphanumerics, ignore case | O(n) | O(1) |
| `maxArea(heights)` | opposite ends, move the shorter wall | O(n) | O(1) |
| `mergeSortedArrays(a, b)` | one pointer per array | O(n + m) | O(n + m) |

## When to use it
- The input is sorted (or a sorted order makes the decision obvious).
- You are looking for a pair, a window or a palindrome.
- You need to compact an array in place (slow pointer = write position).

## Usage

```js
import { pairSum, removeDuplicates, isPalindrome, maxArea } from './two-pointers.js';

pairSum([1, 2, 4, 7, 11, 15], 15);           // [2, 4]  (4 + 11)
removeDuplicates([0, 0, 1, 1, 2]);           // [0, 1, 2]
isPalindrome('No \'x\' in Nixon');           // true
maxArea([1, 8, 6, 2, 5, 4, 8, 3, 7]);        // 49
```

## Common mistakes
- Using `i <= j` in `pairSum`: an element would pair with itself.
- Running pair-sum on unsorted input: the "move left if too small" argument fails.
- In `maxArea`, moving the taller wall: the area can only shrink.
- Treating Unicode letters as alphanumeric when the spec says ASCII only.
