# Permutations (`Permutations`)

Generates all `n!` orderings of a list by backtracking.

## How it works
1. Keep a `used[]` flag per **position** and the `current` partial arrangement.
2. If `current` has `n` values, record a copy.
3. Otherwise, for every position `i = 0..n-1` that is not used: mark it, append `items[i]`,
   recurse, then remove the value and unmark `i`.

Because positions are tried in increasing order, the output is in lexicographic order of the
index sequences (not of the values): `[3, 1, 2]` gives `[3,1,2], [3,2,1], [1,3,2], [1,2,3],
[2,3,1], [2,1,3]`. Equal values are treated as different positions, so `[1, 1, 2]` gives six
lists (with repeats). `[]` gives one empty permutation, `[[]]`.

## Complexity
| Time | Space |
|---|---|
| O(n · n!) | O(n) besides the n! output lists |

## When to use it
- Brute-force search over orderings for small `n` (≤ 10 or so): travelling salesman on a few
  cities, testing an algorithm against every input order, puzzles.
- For distinct permutations of a multiset, sort and skip a value equal to the previous unused
  one; to step through permutations one at a time without recursion, use "next permutation".

## Usage
```java
import algorithms.backtracking.permutations.Permutations;

Permutations.permutations(new int[] {1, 2, 3}); // [[1,2,3],[1,3,2],[2,1,3],[2,3,1],[3,1,2],[3,2,1]]
Permutations.permutations(new int[] {});        // [[]]
```
There are no error cases.

## Common mistakes
- Swap-based generation (swap `i` with each later position): correct set, different order.
- Sorting the input first (changes the order the contract expects).
- Adding the live `current` list instead of a copy (every result ends up empty).

## How to run
`Permutations` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.backtracking.permutations.Permutations
# or, without make:
mvn -q compile && java -cp target/classes algorithms.backtracking.permutations.Permutations
```

## Related lessons
- [subsets](../subsets/README.md): choose / recurse / undo, but each element is in or out.
- [nqueens](../nqueens/README.md): permutations of columns with diagonal pruning.
