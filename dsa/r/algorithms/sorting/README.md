# Sorting (R)

Put numbers in ascending order. Every sort here takes a numeric vector (or a list of numbers) and returns a NEW sorted numeric vector; the input is never changed, `NA` and non-numbers raise `tutorial_value_error`. In everyday R you would call `sort()`; these lessons show how sorting works.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| [bubblesort](bubblesort/README.md) | swap adjacent out-of-order pairs until a pass makes no swap (`bubble_sort`, `bubble_sort_by_key`) | O(n²), O(n) if sorted; O(1) space; stable | built |
| [selectionsort](selectionsort/README.md) | repeatedly move the minimum of the unsorted part to its front (`selection_sort`) | O(n²); O(1) space; not stable | built |
| [insertionsort](insertionsort/README.md) | grow a sorted prefix, sliding each new element into place (`insertion_sort`, `insertion_sort_by_key`) | O(n²), O(n) if nearly sorted; O(1) space; stable | built |
| [mergesort](mergesort/README.md) | split in half, sort both halves, merge (`merge_sort`, `merge_sort_by_key`) | O(n log n); O(n) space; stable | built |
| [quicksort](quicksort/README.md) | median-of-three pivot, three-way partition, recurse on the smaller side (`quick_sort`) | O(n log n) avg, O(n²) worst; O(log n) space; not stable | built |
| [heapsort](heapsort/README.md) | build a max-heap in place, move the maximum to the end (`heap_sort`) | O(n log n); O(1) space; not stable | built |
| [countingsort](countingsort/README.md) | count each whole-number value, write them back in order (`counting_sort`, `counting_sort_by_key`) | O(n + k); O(n + k) space; stable | built |
| [radixsort](radixsort/README.md) | LSD base 10: a stable counting pass per digit, negatives shifted by the minimum (`radix_sort`, `radix_sort_by_key`) | O(d·(n + 10)); O(n) space; stable | built |
| [bucketsort](bucketsort/README.md) | n equal-width buckets over [min, max], insertion sort inside each (`bucket_sort`) | O(n) expected, O(n²) worst; O(n) space | built |
| [shellsort](shellsort/README.md) | insertion sort over shrinking gaps n/2, n/4, ..., 1 (`shell_sort`) | O(n²) worst with these gaps; O(1) space; not stable | built |
| [timsort](timsort/README.md) | natural runs, extended to 32 by binary insertion, merged by the run-stack rules (`tim_sort`, `tim_sort_by_key`) | O(n log n), O(n) on sorted input; O(n) space; stable | built |

## Sorting records by a key (stability)
A sort is **stable** when records with equal keys keep their input order.
To show and test that, each stable sort (bubble, insertion, merge, counting,
radix, tim) also has `<name>_by_key(records, key = core_first_field)`: it
takes a list of records such as `list(list(3, "a"), list(1, "b"))`, reads one
number per record with `key` (default: the first field) and returns the
records reordered by that key alone; the rest of a record is never compared.
The shared key extraction lives in [`core_sort_keys.R`](core_sort_keys.R)
(support code, not a lesson). The non-stable sorts (selection, quick, heap,
shell) and bucket sort have only the numeric version.

```r
source("load_all.R")
records <- list(list(2, "b"), list(1, "x"), list(2, "a"))
tim_sort_by_key(records)    # (1,x) (2,b) (2,a): the two 2s keep their order
```

## Tests
Unit tests: `tests/unit/test-algorithms_sorting_<algorithm>.R` (each starts
with `test_sort_contract()`). Regression: `sorting.json` "cases" per sort in
`tests/regression/test-fixture-algorithms_sorting*.R`; the keys
`extra_cases`, `wide_range_cases` and `stability_cases` for all sorts in
`test-fixture-algorithms_sorting_extended.R`; named bugs in
`test-bugs-algorithms_sorting.R`. Integration: all 11 sorts agree in
`tests/integration/test-algorithms_sorting_allsorts.R`.

## Adding an algorithm here
Create `algorithms/sorting/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_sorting_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
