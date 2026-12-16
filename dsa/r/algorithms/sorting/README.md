# Sorting (R)

Put numbers in ascending order. Every sort here takes a numeric vector (or a list of numbers) and returns a NEW sorted numeric vector; the input is never changed, `NA` and non-numbers raise `tutorial_value_error`. In everyday R you would call `sort()`; these lessons show how sorting works.

| Algorithm | What it does | Complexity | Status |
|---|---|---|---|
| bubblesort | swap adjacent out-of-order pairs until a pass makes no swap | O(n²), O(n) if sorted; O(1) space; stable | coming |
| selectionsort | repeatedly move the minimum of the unsorted part to its front | O(n²); O(1) space; not stable | coming |
| [insertionsort](insertionsort/README.md) | grow a sorted prefix, sliding each new element into place (`insertion_sort`) | O(n²), O(n) if nearly sorted; O(1) space; stable | built |
| [mergesort](mergesort/README.md) | split in half, sort both halves, merge (`merge_sort`) | O(n log n); O(n) space; stable | built |
| [quicksort](quicksort/README.md) | median-of-three pivot, three-way partition, recurse on the smaller side (`quick_sort`) | O(n log n) avg, O(n²) worst; O(log n) space; not stable | built |
| [heapsort](heapsort/README.md) | build a max-heap in place, move the maximum to the end (`heap_sort`) | O(n log n); O(1) space; not stable | built |
| [countingsort](countingsort/README.md) | count each whole-number value, write them back in order (`counting_sort`) | O(n + k); O(k) space; stable | built |
| radixsort | counting sort digit by digit, least significant first | O(d·(n + b)); O(n + b) space | coming |
| bucketsort | spread values into range buckets, sort each bucket | O(n + k) avg, O(n²) worst | coming |
| shellsort | insertion sort over shrinking gaps | between O(n log² n) and O(n^1.5) by gap sequence; O(1) space | coming |
| timsort | find/extend natural runs with insertion sort, merge them | O(n log n), O(n) on sorted input; O(n) space; stable | coming |

## Adding an algorithm here
Create `algorithms/sorting/<algorithm>/` with the code (`<snake_case>.R`,
roxygen `#'` comments, Big-O in the doc comment) and a `README.md`, add
`tests/unit/test-algorithms_sorting_<algorithm>.R`, and change the row above
from "coming" to a link. `load_all.R` finds the new file by itself; see
"Adding a lesson" in [`dsa/r/README.md`](../../README.md).
