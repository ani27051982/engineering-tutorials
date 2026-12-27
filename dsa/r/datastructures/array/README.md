# Dynamic array (R)

File: [`dynamic_array.R`](dynamic_array.R) · class `DynamicArray` (R6)

## Concept
A dynamic array keeps its elements in one contiguous block (here an R list of
fixed length, the *backing store*) that is larger than the number of elements.
Appending writes into the next free slot. When the block is full it is
replaced by one **twice as large** and the elements are copied across.
Capacity starts at 4 and never shrinks.

R's own vectors already grow when you assign past the end, so in real R code
you would write `x[length(x) + 1] <- v`, or better, preallocate. Since R 3.4.0
such an assignment reserves about 5% more than it needs, so a loop of them does
not copy the vector every time; `x <- c(x, v)` always copies all of it.
Building the array by hand shows *why* appending is cheap on average.

## When to use
* You need fast access by position and mostly add at the end.
* You do not know the final size up front.
* Avoid it when you insert/remove at the front a lot (use a linked list or queue).

## Complexity
| Operation | Time | Notes |
|---|---|---|
| `get`, `set`, `size`, `capacity` | O(1) | |
| `push` | amortised O(1) | a resize costs O(n) but happens after n/2 cheap pushes |
| `insert(i, x)`, `remove(i)` | O(n) | later elements shift by one |
| `index_of`, `to_list` | O(n) | |

Space: O(capacity). Once grown past 4, the capacity is below 2 × the largest
size so far; it does not come back down after `remove`.

Any growth factor above 1 gives amortised O(1): with factor f the copies add up
to at most about n · f / (f − 1) over n pushes, so 2n for doubling, 3n for
Java's `ArrayList` (which grows by half) and 21n for R's own 5%. A smaller factor
copies more often and wastes less memory.

## API
Positions are **0-based** (same as the fixtures and the other languages).

| Method | Returns |
|---|---|
| `DynamicArray$new()` | empty array, capacity 4 |
| `push(x)` | `NULL` (invisible) |
| `get(i)` / `set(i, x)` | value / `NULL`; `tutorial_index_error` when `i` is not in `[0, size-1]` |
| `insert(i, x)` | `NULL`; `i` may be `size` (append) |
| `remove(i)` | the removed value |
| `index_of(x)` | first position or `-1` |
| `size()`, `capacity()` | integers |
| `to_list()` | a copy of the elements as an R list |

## Usage
```r
source("load_all.R")
arr <- DynamicArray$new()
for (x in 1:5) arr$push(x * 10)
arr$capacity()      # 8: grew once, from 4
arr$insert(0, 5)
arr$remove(2)       # 20
arr$index_of(40)    # 3
unlist(arr$to_list())  # 5 10 30 40 50
```

## Common mistakes
* **Growing by one slot instead of doubling.** Every push then copies the
  whole array: O(n²) total.
* **`slots[[i]] <- NULL` in R deletes element `i`** and shifts the rest. Use
  `slots[i] <- list(NULL)` to store a NULL value.
* **Writing to an R6 field element by element** (`private$slots[i] <- ...`)
  copies the whole list on every write. The class detaches the list, writes,
  and re-attaches it (see the comment at the top of the file).
* Validating an index *after* growing: a failed `insert` must not change the capacity.
* Off-by-one between the 0-based API and R's 1-based lists: convert in one place.

## How to run
[`dynamic_array.R`](dynamic_array.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/array/dynamic_array.R
```
