# Math

Number-theory building blocks used throughout algorithms and cryptography. JavaScript numbers
are exact integers only up to 2^53, so each lesson states its range (and modular products are
kept below 2^53); use `BigInt` beyond that.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| GCD and LCM | [gcdlcm](gcdlcm/README.md) | Euclid on absolute values; lcm = \|a\| / gcd * \|b\| | O(log min(a, b)) | O(1) |
| Sieve of Eratosthenes | [sieve](sieve/README.md) | cross out multiples from p*p; primes <= n | O(n log log n) | O(n) |
| Fast power | [fastpower](fastpower/README.md) | modular exponentiation by squaring, result in [0, mod) | O(log e) | O(1) |
| Modular inverse | [modularinverse](modularinverse/README.md) | extended Euclid, normalised into [1, m) | O(log m) | O(1) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and add its row
above. See "Adding a lesson" in [`../../README.md`](../../README.md).
