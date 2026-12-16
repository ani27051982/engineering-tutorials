# Two pointers

Two indices walk through an array, either from both ends toward each other or
one slow and one fast. Each step discards possibilities that provably cannot be
the answer, turning many O(n^2) "check every pair" problems into one O(n) pass.
(The two-pointer *merge* of sorted arrays lives with merge sort:
[`../sorting/mergesort`](../sorting/mergesort/README.md), `mergeSortedArrays`.)

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Pair sum | [pairsum](pairsum/README.md) | opposite ends on sorted input; `[i, j]` or `[]` | O(n) | O(1) |
| Remove duplicates | [removeduplicates](removeduplicates/README.md) | slow/fast on sorted input; new array | O(n) | O(n) result |
| Container with most water | [containerwithmostwater](containerwithmostwater/README.md) | opposite ends, move the shorter wall | O(n) | O(1) |
| Three sum | [threesum](threesum/README.md) | sort, fix one element, pair-sum the rest, skip duplicates | O(n^2) | O(n) sorted copy |
| Valid palindrome | [validpalindrome](validpalindrome/README.md) | `isPalindrome`: opposite ends, ASCII alphanumerics, ignore case | O(n) | O(1) |
