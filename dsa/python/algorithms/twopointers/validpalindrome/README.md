# Valid palindrome (two pointers from both ends)

## What it is
Does a string read the same forwards and backwards, considering only ASCII
letters and digits and ignoring case?

```python
is_palindrome(text: str) -> bool
```

## How it works
1. `i` starts at the first character, `j` at the last.
2. While `i < j`:
   * if `text[i]` is not an ASCII letter/digit, skip it (`i += 1`);
   * else if `text[j]` is not, skip it (`j -= 1`);
   * else compare them case-insensitively; a mismatch means `False`; otherwise move both inward.
3. If the pointers meet, it is a palindrome. An empty or all-punctuation string is a palindrome.

No cleaned copy of the string is built.

## Complexity
O(n) time, O(1) extra space.

## When to use it
* Palindrome checks on raw user text.
* The same "skip, compare, move inward" pattern appears in "valid palindrome
  with one deletion" and in reversing only the letters of a string.

## Usage
```python
from algorithms.twopointers.validpalindrome import is_palindrome

assert is_palindrome("A man, a plan, a canal: Panama")
assert not is_palindrome("race a car")
assert is_palindrome("")
```

## Common mistakes
* `str.isalnum()` alone accepts non-ASCII letters such as `é`; the shared spec counts ASCII only.
* Building `cleaned = ...` and comparing with `cleaned[::-1]`: correct, but O(n) extra memory.
* Forgetting to lower-case one side, so `"Aa"` fails.

## How to run
Run the demo in `main()` at the end of `valid_palindrome.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m algorithms.twopointers.validpalindrome.valid_palindrome
```
