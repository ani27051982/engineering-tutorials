# Three sum (`ThreeSum`)

All **distinct value triplets** `[a, b, c]` from three different positions with
`a + b + c == target`. Each triplet is sorted (`a <= b <= c`), the list is sorted, and no
triplet appears twice even when the input has many duplicates.

## How it works
1. Sort a copy of the input.
2. For each index `i` (skip it if `nums[i] == nums[i-1]`, its triplets were already found):
   run the [pair sum](../pairsum/README.md) two-pointer search on `(i, n)` for
   `target - nums[i]`, with `lo = i + 1` and `hi = n - 1`.
3. Sum too small → `lo++`; too large → `hi--`; equal → record `[nums[i], nums[lo], nums[hi]]`,
   then move `lo` past every copy of its value and step `hi` in once.

Because `i` only grows and, for a fixed `i`, `lo` only grows, the output is already in
lexicographic order.

## Complexity
| Time | Space |
|---|---|
| O(n²) (sort O(n log n) + O(n) per `i`) | O(n) for the sorted copy |

## When to use it
- k-sum problems in general: fix `k - 2` values with loops, finish with two pointers
  (O(n^(k-1))). Closest-sum and count-of-triplets variants use the same skeleton.
- A hash set instead of two pointers also gives O(n²) but makes de-duplication messier.

## Usage
```java
import algorithms.twopointers.threesum.ThreeSum;

ThreeSum.threeSum(new int[] {-1, 0, 1, 2, -1, -4}, 0); // [[-1, -1, 2], [-1, 0, 1]]
ThreeSum.threeSum(new int[] {1, 2, 3, 4, 5}, 9);       // [[1, 3, 5], [2, 3, 4]]
ThreeSum.threeSum(new int[] {0, 0}, 0);                 // [] (fewer than three values)
```
There are no error cases. Sums are computed in `long`.

## Common mistakes
- Reporting duplicate triplets (not skipping equal `nums[i]` or equal `lo` values after a hit).
- Hard-coding the target 0.
- Reusing one position twice (`lo` must start at `i + 1`).
- Sorting the caller's array in place.

## How to run
`ThreeSum` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.twopointers.threesum.ThreeSum
# or, without make:
mvn -q compile && java -cp target/classes algorithms.twopointers.threesum.ThreeSum
```

## Related lessons
- [pairsum](../pairsum/README.md): the inner loop.
- [sorting](../../sorting/README.md): the sort that makes two pointers possible.
