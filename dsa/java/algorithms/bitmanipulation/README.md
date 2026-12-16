# Bit manipulation

Use the binary representation of integers directly: masks, shifts and XOR tricks that replace loops or extra memory. Watch operator precedence: in Java `==` binds tighter than `&`, so always parenthesise `(x & mask) == 0`. Each algorithm lives in its own folder (`algorithms.bitmanipulation.<folder>.<Class>`) with code, a README and tests.

| Folder | Class | Summary | Time | Space | Status |
|---|---|---|---|---|---|
| [countsetbits](countsetbits/README.md) | `CountSetBits` | number of 1 bits (Kernighan: `x & (x - 1)`) | O(set bits) | O(1) | done |
| [poweroftwo](poweroftwo/README.md) | `PowerOfTwo` | `x > 0 && (x & (x - 1)) == 0` | O(1) | O(1) | done |
| [singlenumber](singlenumber/README.md) | `SingleNumber` | the element that appears once, by XOR | O(n) | O(1) | done |
| [bitmasksubsets](bitmasksubsets/README.md) | `BitmaskSubsets` | enumerate subsets as bit masks 0 .. 2ⁿ - 1 | O(n · 2ⁿ) | O(n · 2ⁿ) output | done |

Tests: one unit test class per lesson in `tests/unit/algorithms/bitmanipulation/<folder>/`; the `bitmanipulation.json` fixture in `tests/regression/algorithms/BitManipulationFixturesTest.java`; named bug regressions in `tests/regression/algorithms/BitManipulationNamedBugsTest.java`; cross-checks in `tests/integration/AlgorithmsMore*Test.java`.
