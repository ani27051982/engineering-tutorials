# Remove duplicates from a sorted list (`RemoveDuplicates`)

Return the distinct values of an **ascending** list, in order. A slow "write" pointer trails a
fast "read" pointer; in sorted data, duplicates are adjacent, so a new value only has to be
compared with the last value written.

## How it works
1. The output list is the slow pointer: it holds the distinct values written so far.
2. Read each value (the fast pointer). If the output is empty or its last value differs, append
   the value; otherwise skip it.

The classic in-place array version writes to `a[write++]` instead of appending; the idea is the
same. This version returns a new list and leaves the input untouched.

## Complexity
| Time | Space |
|---|---|
| O(n) | O(n) for the output (O(1) extra in the in-place variant) |

## When to use it
- De-duplicating sorted data, or data you are about to sort anyway (sort + dedupe is
  O(n log n), often simpler and more cache-friendly than a hash set).
- Unsorted data where order of first appearance matters: use a `LinkedHashSet`.

## Usage
```java
import algorithms.twopointers.removeduplicates.RemoveDuplicates;

RemoveDuplicates.removeDuplicates(List.of(0, 0, 1, 1, 1, 2, 2, 3)); // [0, 1, 2, 3]
```

## Common mistakes
- Using it on unsorted data: only *adjacent* duplicates are removed.
- Comparing with `!=` on boxed `Integer`s (identity, not value); compare with `compareTo` or
  `equals`.

## How to run
`RemoveDuplicates` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.twopointers.removeduplicates.RemoveDuplicates
# or, without make:
mvn -q compile && java -cp target/classes algorithms.twopointers.removeduplicates.RemoveDuplicates
```
