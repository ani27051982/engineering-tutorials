# Sliding window

Maintain a contiguous window over a sequence and update its summary incrementally as it grows or shrinks, instead of recomputing every window from scratch. Fixed-size windows slide one step at a time; variable-size windows expand on the right and shrink on the left, and each index enters and leaves once, which is why they run in O(n). Each algorithm lives in its own folder (`algorithms.slidingwindow.<folder>.<Class>`) with code, a README and tests.

| Folder | Class | Summary | Time | Space | Status |
|---|---|---|---|---|---|
| [maxsumsubarray](maxsumsubarray/README.md) | `MaxSumSubarray` | maximum sum of a window of fixed size k | O(n) | O(1) | done |
| [longestsubstringwithoutrepeats](longestsubstringwithoutrepeats/README.md) | `LongestSubstringWithoutRepeats` | longest substring with all characters distinct (leftmost) | O(n) | O(alphabet) | done |
| [minimumwindowsubstring](minimumwindowsubstring/README.md) | `MinimumWindowSubstring` | shortest window containing all characters of t, with multiplicity | O(\|s\| + \|t\|) | O(alphabet) | done |

Tests: one unit test class per lesson in `tests/unit/algorithms/slidingwindow/<folder>/`; the `slidingwindow.json` fixture in `tests/regression/algorithms/SlidingWindowFixturesTest.java`; named bug regressions in `tests/regression/algorithms/SlidingWindowNamedBugsTest.java`; cross-checks in `tests/integration/AlgorithmsMore*Test.java`.
