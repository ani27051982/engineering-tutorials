# String matching

Find every occurrence of a pattern in a text, or structure inside a string, faster than comparing at every position. The four search lessons share one contract: every 0-based start index, ascending, overlapping matches included; an empty pattern is an error. Each algorithm lives in its own folder (`algorithms.stringmatching.<folder>.<Class>`) with code, a README and tests.

| Folder | Class | Summary | Time | Space | Status |
|---|---|---|---|---|---|
| [naive](naive/README.md) | `NaiveSearch` | compare the pattern at every position | O(n · m) | O(1) | done |
| [kmp](kmp/README.md) | `KnuthMorrisPratt` | prefix function; never move back in the text | O(n + m) | O(m) | done |
| [rabinkarp](rabinkarp/README.md) | `RabinKarp` | rolling hash, verify every hash hit | O(n + m) expected | O(1) | done |
| [zalgorithm](zalgorithm/README.md) | `ZAlgorithm` | Z-array of longest prefix matches; search on pattern + text | O(n + m) | O(n + m) | done |
| [manacher](manacher/README.md) | `Manacher` | longest palindromic substring (leftmost) | O(n) | O(n) | done |

Tests: one unit test class per lesson in `tests/unit/algorithms/stringmatching/<folder>/`; the `stringmatching.json` fixture in `tests/regression/algorithms/StringMatchingFixturesTest.java`; named bug regressions in `tests/regression/algorithms/StringMatchingNamedBugsTest.java`; cross-checks in `tests/integration/AlgorithmsMore*Test.java`.
