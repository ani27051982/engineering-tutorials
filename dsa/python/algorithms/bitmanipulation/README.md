# Bit manipulation

Use the binary representation of integers directly: masks, shifts and XOR.

No algorithm in this category is built yet. Each one will get its own folder
`algorithms/bitmanipulation/<algorithm>/` with code and a README.

| Algorithm | Status | One line | Time | Space |
|---|---|---|---|---|
| countsetbits | coming | number of 1 bits, clearing the lowest one each step (Kernighan) | O(number of set bits) | O(1) |
| poweroftwo | coming | `n > 0 and n & (n - 1) == 0` | O(1) | O(1) |
| singlenumber | coming | the element that appears once when all others appear twice (XOR) | O(n) | O(1) |
| bitmasksubsets | coming | enumerate all subsets as the integers 0 .. 2^n - 1 | O(n · 2^n) | O(n) beyond output |
