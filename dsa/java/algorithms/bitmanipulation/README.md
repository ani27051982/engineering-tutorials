# Bit manipulation

Use the binary representation of integers directly: masks, shifts and XOR tricks that replace loops or extra memory. Nothing is built yet in Java; each algorithm will get its own folder
(`algorithms.bitmanipulation.<folder>.<Class>`) with code, a README and tests.

| Folder | Summary | Time | Space | Status |
|---|---|---|---|---|
| countsetbits | number of 1 bits (Kernighan: `x & (x - 1)`) | O(set bits) | O(1) | coming |
| poweroftwo | `x > 0 && (x & (x - 1)) == 0` | O(1) | O(1) | coming |
| singlenumber | the element that appears once, by XOR | O(n) | O(1) | coming |
| bitmasksubsets | enumerate subsets as bit masks | O(n · 2ⁿ) | O(1) | coming |
