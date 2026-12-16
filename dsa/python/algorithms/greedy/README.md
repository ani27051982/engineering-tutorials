# Greedy algorithms

Build the answer one locally best choice at a time, never undoing a choice. Each lesson shows why its greedy rule is safe (an exchange argument).

No algorithm in this category is built yet. Each one will get its own folder
`algorithms/greedy/<algorithm>/` with code and a README.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| activityselection | coming | pick the most non-overlapping intervals: always take the one that ends first | O(n log n) | O(n) |
| fractionalknapsack | coming | items may be split: take the best value per weight first | O(n log n) | O(n) |
| huffmancoding | coming | optimal prefix-free code: repeatedly merge the two least frequent symbols | O(n log n) | O(n) |
| jobsequencing | coming | schedule unit jobs with deadlines for maximum profit: most profitable first, latest free slot | O(n log n) with union-find | O(n) |
