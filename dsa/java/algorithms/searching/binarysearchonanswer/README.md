# Binary search on the answer (`BinarySearchOnAnswer`)

Binary search does not need a sorted array: it needs a yes/no **predicate** that flips exactly
once over a range of candidate answers (`false, ..., false, true, ..., true`). Then binary search
finds the flip point in O(log range) predicate evaluations. Three worked examples:

| Method | Question | Search range | Predicate |
|---|---|---|---|
| `integerSquareRoot(n)` | largest `x` with `x * x <= n` | `[0, min(n, 3_037_000_499)]` | `mid * mid <= n` |
| `shipWithinDays(weights, days)` | smallest ship capacity that delivers the packages, in order, within `days` days | `[max(weights), sum(weights)]` | greedy day count ≤ `days` |
| `minEatingSpeed(piles, h)` | smallest speed `k` that eats every pile within `h` hours | `[1, max(piles)]` | `sum(ceil(p / k)) <= h` |

## How it works
1. Pick the range so that one end surely satisfies the predicate and the other surely does not
   (or is the smallest/largest candidate).
2. Keep an invariant, e.g. "`hi` works, everything below `lo` fails".
3. `mid = lo + (hi - lo) / 2`; if `mid` works, `hi = mid`, else `lo = mid + 1` (for "last true",
   round `mid` **up** and use `lo = mid` / `hi = mid - 1`).
4. When `lo == hi`, that is the answer.

Why the predicates flip once:
- **Integer square root:** squares grow with `x`. The upper bound is capped at
  `floor(sqrt(Long.MAX_VALUE))` so `mid * mid` never overflows.
- **Ship within days:** a greedy loader (start a new day when the next package does not fit) uses
  the fewest days for a given capacity, and a bigger ship never needs more days. Below the
  heaviest package nothing works at all, which is why the range starts at `max(weights)`.
- **Koko's bananas:** a faster speed never needs more hours; `ceil(p / k)` is computed exactly as
  `(p + k - 1) / k` in `long`.

## Complexity
| Method | Time | Space |
|---|---|---|
| `integerSquareRoot` | O(log n) | O(1) |
| `shipWithinDays` | O(n log(sum of weights)) | O(1) |
| `minEatingSpeed` | O(n log(max pile)) | O(1) |

## When to use it
- "Find the smallest/largest value such that ..." problems where checking one candidate is easy
  but constructing the answer directly is hard: capacities, speeds, minimum maximum distances,
  integer roots.
- Exact integer answers where floating point (`(long) Math.sqrt(n)`, `Math.ceil(p / (double) k)`)
  can round the wrong way for large inputs.

## Usage
```java
import algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer;

BinarySearchOnAnswer.integerSquareRoot(1023);                                    // 31
BinarySearchOnAnswer.shipWithinDays(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, 5); // 15
BinarySearchOnAnswer.minEatingSpeed(new int[] {3, 6, 7, 11}, 8);                // 4
```
Invalid input throws `IllegalArgumentException`: a negative `n`; empty `weights`, a weight ≤ 0 or
`days < 1`; empty `piles`, a pile ≤ 0 or `h` smaller than the number of piles.

## Common mistakes
- Rounding `mid` **down** while doing `lo = mid`: when `hi = lo + 1` the loop never progresses.
- Letting `mid * mid` overflow for large inputs; cap the upper bound first.
- Starting the ship capacity search at 1: a capacity below the heaviest package is never valid.
- Summing weights or hours in `int`: large inputs overflow.
- Using a predicate that is not monotonic: binary search then returns an arbitrary flip point.

## How to run
`BinarySearchOnAnswer` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer
# or, without make:
mvn -q compile && java -cp target/classes algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer
```

## Related lessons
[binarysearch](../binarysearch/README.md) (lower bound, the same loop on an array),
[ternarysearch](../ternarysearch/README.md).
