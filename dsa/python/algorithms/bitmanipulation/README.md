# Bit manipulation

Use the binary representation of integers directly: masks, shifts and XOR.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| [countsetbits](countsetbits/README.md) | ready | `count_set_bits(n)`: number of 1 bits, clearing the lowest one each step (Kernighan) | O(number of set bits) | O(1) |
| [poweroftwo](poweroftwo/README.md) | ready | `is_power_of_two(n)`: `n > 0 and n & (n - 1) == 0` | O(1) | O(1) |
| [singlenumber](singlenumber/README.md) | ready | `single_number(nums)`: the element that appears once when all others appear twice (XOR) | O(n) | O(1) |
| [bitmasksubsets](bitmasksubsets/README.md) | ready | `bitmask_subsets(items)`: all subsets as the integers 0 .. 2^n - 1 | O(n · 2^n) | O(n) beyond output |

## Usage
```python
from algorithms.bitmanipulation.countsetbits import count_set_bits
from algorithms.bitmanipulation.singlenumber import single_number

assert count_set_bits(13) == 3
assert single_number([4, 1, 2, 1, 2]) == 4
```
