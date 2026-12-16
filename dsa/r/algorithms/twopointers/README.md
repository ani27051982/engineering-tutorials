# Two pointers (R)

Two indices walk through the data, usually from both ends towards each other, and each step rules out candidates that cannot be the answer: many O(n²) pair searches become one O(n) pass. Positions are 0-based.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [pairsum](pairsum/README.md) | two values of a sorted vector that add up to a target (`pair_sum`) | O(n) | built |
| [removeduplicates](removeduplicates/README.md) | distinct values of a sorted vector (slow/fast pointers) (`remove_duplicates`) | O(n) | built |
| [containerwithmostwater](containerwithmostwater/README.md) | two lines holding the most water; move the shorter side (`max_area`) | O(n) | built |
| [threesum](threesum/README.md) | all distinct value triplets summing to a target (`three_sum`) | O(n²) | built |
| [validpalindrome](validpalindrome/README.md) | palindrome check on ASCII letters and digits, ignoring case (`is_palindrome`) | O(n) | built |

## Adding an algorithm here
Create `algorithms/twopointers/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_twopointers_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
