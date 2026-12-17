# Radix sort (`RadixSort`)

LSD (least significant digit first) radix sort, base 10: distribute the elements by their ones
digit, then by their tens digit, and so on. Each distribution is **stable**, and that is the
whole reason it works. No element is ever compared with another.

## How it works
1. Shift every key by the minimum: `shifted = key - min` (always ≥ 0, computed in `long`).
   Digits are taken from the shifted value, so negative numbers need no special case; whole
   elements are moved, so nothing has to be shifted back.
2. `place = 1`. Repeat:
   - Put each element, in input order, into bucket `(shifted / place) % 10`.
   - Concatenate buckets 0..9.
   - `place *= 10`; stop when `place > max - min` (every digit of the largest shifted key is
     done). There is always at least one pass.
3. Why it is correct: after the pass for digit `d`, elements are ordered by their last `d + 1`
   digits. The pass orders by digit `d`, and ties on that digit keep the order from the earlier
   passes because the pass is stable.

Example: `[170, 45, 75, 90, 802, 24, 2, 66]` → by ones `[170, 90, 802, 2, 24, 45, 75, 66]` →
by tens `[802, 2, 24, 45, 66, 170, 75, 90]` → by hundreds `[2, 24, 45, 66, 75, 90, 170, 802]`.

## Complexity
| Time | Extra space | Stable |
|---|---|---|
| O(d · (n + 10)), d = number of digits of max − min | O(n) | yes |

## When to use it
- Large numbers of fixed-width integer keys (IDs, timestamps, IP addresses): with base 256 and
  4 passes it sorts 32-bit keys in linear time.
- Strings of equal length (one pass per character position).
- **Not** for few elements or keys with very many digits, where an O(n log n) comparison sort is
  simpler and as fast.

## Usage
```java
import algorithms.sorting.radixsort.RadixSort;

RadixSort.radixSort(List.of(170, -45, 75, -802));       // [-802, -45, 75, 170]
RadixSort.radixSortByKey(records, Record::key);          // stable by key
```

## Common mistakes
- Taking digits of negative numbers directly: `-45 % 10` is `-5` in Java (but `5` in Python),
  which gives a negative bucket index. Shift by the minimum first.
- An unstable pass (e.g. writing the counting step left to right with end positions): later
  passes destroy the order earlier passes built.
- `max - min` in `int`: for keys in `[-10^9, 10^9]` the span is 2·10^9 and overflows.

## How to run
`RadixSort` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.radixsort.RadixSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.radixsort.RadixSort
```

## Related lessons
[countingsort](../countingsort/README.md) (the stable distribution step),
[bucketsort](../bucketsort/README.md), [timsort](../timsort/README.md).
