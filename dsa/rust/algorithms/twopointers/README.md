# Two pointers (Rust)

Keep two indices into a sequence and move them based on what you see; each move rules out
candidates for good, so "try every pair" (O(n²)) becomes O(n). It needs structure: sorted input,
or a symmetry such as a palindrome. Each algorithm has its own folder.

| Folder | Function | One-line summary | Time | Extra space | Status |
|---|---|---|---|---|---|
| [`pairsum/`](pairsum/README.md) | `pair_sum` | two values in a sorted array that add up to a target | O(n) | O(1) | built |
| [`removeduplicates/`](removeduplicates/README.md) | `remove_duplicates` | each distinct value of a sorted array once | O(n) | O(n) new `Vec` | built |
| [`containerwithmostwater/`](containerwithmostwater/README.md) | `max_area` | two walls that hold the most water | O(n) | O(1) | built |
| [`threesum/`](threesum/README.md) | `three_sum` | all distinct value triplets summing to a target (sort + pair sum) | O(n²) | O(n) sorted copy | built |
| [`validpalindrome/`](validpalindrome/README.md) | `is_palindrome` | same forwards and backwards, alphanumerics only, any case | O(n) | O(n) | built |
