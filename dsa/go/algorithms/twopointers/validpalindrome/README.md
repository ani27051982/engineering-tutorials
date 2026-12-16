# Valid palindrome (Go)

Package `tutorials/dsa/algorithms/twopointers/validpalindrome`, file
`valid_palindrome.go`.

## What it is

Does a text read the same forwards and backwards, considering only ASCII
letters and digits and ignoring case? "A man, a plan, a canal: Panama" does.

## How it works

1. `i = 0`, `j = len(text) - 1` (byte indices).
2. While `i < j`: skip a byte at `i` (or `j`) that is not an ASCII letter or
   digit; otherwise compare the two lower-cased bytes, return false on a
   mismatch, and move both pointers inward.
3. Return true.

Working on bytes is safe: in UTF-8 every byte of a multi-byte character is
>= 0x80, so it can never look like an ASCII letter or digit and is skipped.

## Complexity

O(n) time, O(1) space (no cleaned copy of the string is built).

## When to use it

Input validation puzzles, the "opposite ends" two-pointer pattern in its
simplest form.

## API

```go
func IsPalindrome(text string) bool
```

## Usage

```go
validpalindrome.IsPalindrome("Was it a car or a cat I saw?") // true
```

## Common mistakes

* **`unicode.IsLetter`** when the contract says ASCII only: inputs like
  "été" would compare accented letters and disagree with the other five
  languages.
* **Building a filtered, reversed copy**: correct but O(n) extra memory.
* **Treating digits and letters as equal after lower-casing** ("0P" is not
  a palindrome).
