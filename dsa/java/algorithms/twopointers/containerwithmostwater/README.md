# Container with most water (`ContainerWithMostWater`)

Given vertical lines of heights `h[0..n-1]` at x = 0..n-1, choose two lines that, together with
the x-axis, hold the most water: maximise `(j - i) * min(h[i], h[j])`.

## How it works
1. Start with the widest container: `i = 0`, `j = n - 1`.
2. Record its area.
3. Move the pointer at the **shorter** line inward (`i++` if `h[i] < h[j]`, else `j--`) and repeat
   while `i < j`.

Why moving the shorter line is safe: the shorter line limits the height. Any container that
keeps it and moves the other end inward is narrower and no taller, so it can never be better.
Discarding the shorter line loses nothing.

## Complexity
| Time | Space |
|---|---|
| O(n) (versus O(n²) for trying every pair) | O(1) |

## When to use it
- This problem, and the general pattern "start wide and shrink from the side that limits the
  answer".
- Not to be confused with "trapping rain water", which sums water above every bar.

## Usage
```java
import algorithms.twopointers.containerwithmostwater.ContainerWithMostWater;

ContainerWithMostWater.maxArea(List.of(1, 8, 6, 2, 5, 4, 8, 3, 7)); // 49
```
Returns a `long` (0 for fewer than two lines) so large heights cannot overflow.

## Common mistakes
- Moving the taller line: can skip the optimal pair.
- Computing the area in `int`: width × height can exceed 2³¹ − 1.

## How to run
`ContainerWithMostWater` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.twopointers.containerwithmostwater.ContainerWithMostWater
# or, without make:
mvn -q compile && java -cp target/classes algorithms.twopointers.containerwithmostwater.ContainerWithMostWater
```
