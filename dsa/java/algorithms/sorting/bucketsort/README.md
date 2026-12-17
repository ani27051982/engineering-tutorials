# Bucket sort (`BucketSort`)

Scatter the elements into `n` equal-width **buckets** that cover `[min, max]`, sort each (small)
bucket with insertion sort, and concatenate. When the keys are spread evenly, each bucket holds
about one element and the whole sort is linear.

## How it works
1. `n = size`; find `min` and `max`; `width = max - min + 1`.
2. Bucket of `x` is `(key(x) - min) * n / width` (integer division, computed in `long`). The
   numerator is at most `(max - min) * n`, strictly less than `width * n`, so the index is always
   in `[0, n - 1]`.
3. Append elements to their buckets **in input order**.
4. Insertion-sort each bucket (stable, fast on tiny lists) and concatenate buckets 0..n−1. Bucket
   `b` only holds keys smaller than those of bucket `b + 1`, so the result is sorted, and stable.

## Complexity
| Best / expected (uniform keys) | Worst | Extra space | Stable |
|---|---|---|---|
| O(n) | O(n²) (everything in one bucket) | O(n) | yes (as implemented) |

## When to use it
- Keys roughly uniformly distributed over a known range (random IDs, hash values, uniformly
  sampled measurements).
- **Not** for skewed data (e.g. `[1, 2, 3, 10^9]`): almost everything lands in bucket 0 and the
  insertion sort inside it is quadratic.

## Usage
```java
import algorithms.sorting.bucketsort.BucketSort;

BucketSort.bucketSort(List.of(29, -3, 25, 3, 49, 9));  // [-3, 3, 9, 25, 29, 49]
BucketSort.bucketSortByKey(records, Record::key);       // stable by key
```

## Common mistakes
- Dividing by `max - min` instead of `max - min + 1`: the maximum lands in bucket `n`, one past
  the end (or, when all keys are equal, you divide by zero).
- Computing `(key - min) * n` in `int`: with keys up to 10^9 it overflows.
- Using an unstable sort inside buckets when stability matters.

## How to run
`BucketSort` has a `main` that demonstrates this lesson and prints each step. From the repository
root:
```bash
cd dsa/java
make run CLASS=algorithms.sorting.bucketsort.BucketSort
# or, without make:
mvn -q compile && java -cp target/classes algorithms.sorting.bucketsort.BucketSort
```

## Related lessons
[insertionsort](../insertionsort/README.md) (used inside each bucket),
[countingsort](../countingsort/README.md), [radixsort](../radixsort/README.md).
