# Two pointers (Go)

Package `tutorials/dsa/algorithms/twopointers`, file `two_pointers.go`.

## What it is

Two indices move through a slice, and each step safely rules out at least one
candidate, so a whole family of "check every pair" O(n^2) problems become one
O(n) pass. Two flavours:

* **Opposite ends**: `i` starts at the left, `j` at the right, and they move
  towards each other (`PairSum`, `IsPalindrome`, `MaxArea`).
* **Same direction, different speeds**: a slow pointer marks where the
  result ends and a fast pointer scans ahead (`RemoveDuplicates`).

## When to use it

* The input is sorted (or a sorted order makes the decision obvious).
* You are looking for a pair or a window with some property.
* You can say, at each step, which pointer can move without missing an
  answer. That argument is the proof of correctness; write it down.

## Complexity

All four functions run in O(n) time. `PairSum`, `IsPalindrome` and
`MaxArea` use O(1) extra space; `RemoveDuplicates` returns a new slice
(O(n)).

## API

```go
func PairSum(sorted []int, target int) []int          // [i, j] or [] (never nil)
func RemoveDuplicates[T comparable](sorted []T) []T  // new slice, input untouched
func IsPalindrome(text string) bool                  // ASCII letters/digits, case-insensitive
func MaxArea(heights []int) int                       // container with most water
```

## Usage

```go
twopointers.PairSum([]int{3, 8, 12, 15, 21}, 27)       // [2 3] (12 + 15)
twopointers.RemoveDuplicates([]int{1, 1, 2, 3, 3})     // [1 2 3]
twopointers.IsPalindrome("Was it a car or a cat I saw?") // true
twopointers.MaxArea([]int{1, 8, 6, 2, 5, 4, 8, 3, 7})  // 49
```

## Common mistakes

* **`i <= j` in `PairSum`**: an element would be paired with itself.
* **Moving the taller line in `MaxArea`**: the width shrinks while the
  height is still capped by the shorter line, so the area can only drop;
  you would skip the real answer.
* **`unicode.IsLetter` in `IsPalindrome`** when the contract says ASCII
  only: inputs like "été" would then compare accented letters and disagree
  with the other five languages.
* **Running `RemoveDuplicates` on unsorted input**: it only removes
  *adjacent* duplicates.
