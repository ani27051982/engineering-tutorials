# Single number (`SingleNumber`)

Every value in the array appears exactly twice except one; find that one in O(n) time and O(1)
extra space.

## How it works
XOR (`^`) is associative and commutative, `x ^ x = 0` and `x ^ 0 = x`. XOR-ing all values,
in any order, cancels every pair and leaves the single value:
`2 ^ 2 ^ 1 = 0 ^ 1 = 1`. The accumulator starts at 0, the identity of XOR. Being bitwise, it
works for negative numbers too. The "every other value twice" precondition is not checked.

## Complexity
| Time | Space |
|---|---|
| O(n) | O(1) (a hash set would need O(n)) |

## When to use it
- Finding the odd one out, missing number in `0..n` (XOR the indices too), swapping without a
  temporary, simple parity checksums.
- If others appear three times, count each bit position mod 3 instead.

## Usage
```java
import algorithms.bitmanipulation.singlenumber.SingleNumber;

SingleNumber.singleNumber(new int[] {4, 1, 2, 1, 2}); // 4
SingleNumber.singleNumber(new int[] {-3, 7, 7});      // -3
```
An empty array throws `IllegalArgumentException`.

## Common mistakes
- Starting the accumulator at `nums[0]` and then XOR-ing `nums[0]` again (cancels it).
- Using a sum instead of XOR (pairs do not cancel).

## How to run
`SingleNumber` has a `main` that demonstrates this lesson and prints each step. From the
repository root:
```bash
cd dsa/java
make run CLASS=algorithms.bitmanipulation.singlenumber.SingleNumber
# or, without make:
mvn -q compile && java -cp target/classes algorithms.bitmanipulation.singlenumber.SingleNumber
```

## Related lessons
- [countsetbits](../countsetbits/README.md), [poweroftwo](../poweroftwo/README.md): other bit identities.
