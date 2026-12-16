# Two pointers

Keep two indices into a sequence and move them based on what you see, so each step rules out
many candidates at once. Typical shapes: two pointers moving **toward each other** from both
ends, or a **slow and a fast** pointer moving the same way. Many O(n²) "try every pair" problems
become O(n). Each problem lives in its own folder (`algorithms.twopointers.<folder>.<Class>`).

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| [pairsum](pairsum/README.md) | `[i, j]` with `sorted[i] + sorted[j] == target`, or `[]` | O(n) | O(1) | done |
| [removeduplicates](removeduplicates/README.md) | distinct values of a sorted list (slow/fast pointers) | O(n) | O(n) output | done |
| [validpalindrome](validpalindrome/README.md) | `isPalindrome`, ASCII alphanumerics, case-insensitive | O(n) | O(1) | done |
| [containerwithmostwater](containerwithmostwater/README.md) | `maxArea`: always move the shorter line | O(n) | O(1) | done |
| threesum | all unique triples summing to zero (sort + pair sum) | O(n²) | O(1) extra | coming |

Tests: `tests/unit/algorithms/twopointers/<folder>/` and the `twopointers.json` fixture in
`tests/regression/algorithms/TwoPointersFixturesTest.java`.
