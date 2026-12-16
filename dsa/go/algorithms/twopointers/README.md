# Two pointers (Go)

Two indices move through a slice, and each step safely rules out at least
one candidate, turning many O(n^2) "check every pair" problems into one O(n)
pass. Two flavours: **opposite ends** moving towards each other, and **same
direction at different speeds**. Each algorithm is its own package.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| Pair sum | [`pairsum/`](pairsum/README.md) | `[i, j]` with `a[i] + a[j] == target` in a sorted slice | O(n) | O(1) |
| Remove duplicates | [`removeduplicates/`](removeduplicates/README.md) | new slice with one copy of each value of a sorted slice | O(n) | O(n) |
| Container with most water | [`containerwithmostwater/`](containerwithmostwater/README.md) | max `(j - i) * min(h[i], h[j])`, move the shorter line | O(n) | O(1) |
| Three sum | [`threesum/`](threesum/README.md) | distinct sorted triplets with a + b + c == target | O(n^2) | O(n) |
| Valid palindrome | [`validpalindrome/`](validpalindrome/README.md) | palindrome over ASCII letters/digits, case-insensitive | O(n) | O(1) |
