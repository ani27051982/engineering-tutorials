# Greedy algorithms

Make the locally best choice at every step and never revisit it. Fast and simple, but only correct when the problem has the greedy-choice property; each lesson says why its choice is safe (usually an exchange argument: any optimal answer can be changed step by step into the greedy one without getting worse). Each algorithm lives in its own folder (`algorithms.greedy.<folder>.<Class>`) with code, a README and tests.

| Folder | Class | Summary | Time | Space | Status |
|---|---|---|---|---|---|
| [activityselection](activityselection/README.md) | `ActivitySelection` | most non-overlapping intervals: always take the one that ends first | O(n log n) | O(n) | done |
| [fractionalknapsack](fractionalknapsack/README.md) | `FractionalKnapsack` | take items by value/weight ratio, splitting the last one | O(n log n) | O(n) | done |
| [huffmancoding](huffmancoding/README.md) | `HuffmanCoding` | optimal prefix-free code by merging the two rarest subtrees (canonical ties) | O(n log n) | O(n) | done |
| [jobsequencing](jobsequencing/README.md) | `JobSequencing` | unit jobs with deadlines: highest profit first, latest free slot | O(n log n + n·D) | O(n + D) | done |

Tests: one unit test class per lesson in `tests/unit/algorithms/greedy/<folder>/`; the `greedy.json` fixture in `tests/regression/algorithms/GreedyFixturesTest.java`; named bug regressions in `tests/regression/algorithms/GreedyNamedBugsTest.java`; cross-checks in `tests/integration/AlgorithmsMore*Test.java`.
