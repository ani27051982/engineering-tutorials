# Data structures and algorithms

The same ten lessons in six languages. Data structures and algorithms are in
separate folders inside each language:

| | Java | Python | Node.js | Go | Rust | R |
|---|---|---|---|---|---|---|
| Language guide | [java](java/) | [python](python/) | [nodejs](nodejs/) | [go](go/) | [rust](rust/) | [r](r/) |

## Data structures (`<language>/datastructures/`)

| Topic | What it teaches | Key operations and cost |
|---|---|---|
| `array` | A dynamic array that starts at capacity 4 and doubles when full | get/set O(1), push amortised O(1), insert/remove O(n) |
| `linkedlist` | A singly linked list with head and tail pointers, in-place reversal | push front/back O(1), pop front O(1), pop back O(n), find O(n) |
| `stack` | LIFO on top of an array | push, pop, peek O(1) |
| `queue` | FIFO on a circular buffer that grows by doubling and unrolls the wrapped part | enqueue amortised O(1), dequeue O(1) |
| `binarysearchtree` | An unbalanced BST: insert, search, the three delete cases, traversals | O(h) per operation, h = log n when balanced, n when not |

## Algorithms (`<language>/algorithms/`)

| Topic | Examples | Cost |
|---|---|---|
| `sorting` | insertion, merge, quick (median-of-three, smaller side first), heap, counting | O(n²) / O(n log n) / O(n log n) expected / O(n log n) / O(n + k) |
| `searching` | linear, binary (leftmost), lower bound, search in a rotated array, integer square root | O(n) / O(log n) |
| `graph` | BFS on the tutorial queue, recursive-order DFS, Dijkstra, Kahn's topological sort | O(V + E), O((V + E) log V) |
| `dynamicprogramming` | Fibonacci (memo and bottom-up), coin change, longest common subsequence, 0/1 knapsack | O(n), O(n·amount), O(n·m), O(n·W) |
| `twopointers` | pair sum in a sorted array, remove duplicates, palindrome check, container with most water | O(n) |

## Tests

* **Unit:** each topic alone.
* **Integration:** sort output fed to binary search, BST in-order equal to merge
  sort, BFS/DFS/Dijkstra agreeing on what is reachable, reversing a queue with
  the stack, DP answers checked against brute force on seeded random input.
* **Regression:** the files in [`fixtures/regression`](fixtures/regression),
  identical for all six languages, plus named bug tests.

Data-structure fixtures are operation scripts:

```json
{ "name": "LIFO order",
  "ops":      [["push", 1], ["push", 2], ["pop"], ["peek"], ["pop"], ["pop"]],
  "expected": [null,        null,        2,       1,        1,       "error"] }
```

`null` means the operation returns nothing and `"error"` means it must fail.
To add a case, edit `../tools/generate_fixtures.py` and run `make fixtures`
from the repo root.
