# Valid palindrome

Does a string read the same forwards and backwards, considering only ASCII
letters and digits and ignoring case?

File: [`valid-palindrome.js`](valid-palindrome.js) · API: `isPalindrome(text)` → boolean

## How it works
1. `i` starts at the front, `j` at the back.
2. Skip any character at `i` or `j` that is not `[A-Za-z0-9]`.
3. Compare the two characters case-insensitively; on a mismatch return `false`, else move both inward.
4. When the pointers meet, every pair matched: return `true`.

## Complexity
Time O(n), space O(1) (no cleaned copy of the string is built).

## When to use it
- Palindrome checks on user input, and as the inner loop of "valid palindrome after
  removing one character" style problems.

## Usage
```js
import { isPalindrome } from './valid-palindrome.js';

isPalindrome('A man, a plan, a canal: Panama');   // true
isPalindrome('race a car');                       // false
```

## Common mistakes
- Treating Unicode letters (é) as alphanumeric when the contract says ASCII only.
- Building `text.toLowerCase().replace(...)` and reversing it: correct, but O(n) extra memory.
- Forgetting that the empty string (and a string of only punctuation) is a palindrome.

## How to run
`valid-palindrome.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node algorithms/twopointers/validpalindrome/valid-palindrome.js
```
