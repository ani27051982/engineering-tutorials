# Math

Number-theory building blocks used throughout algorithms and cryptography.

No lesson is built yet in Node.js; every row below is coming.

| Algorithm | Folder | Summary | Time | Space |
|---|---|---|---|---|
| GCD and LCM | `gcdlcm/` (coming) | Euclid's algorithm; lcm = a / gcd * b | O(log min(a, b)) | O(1) |
| Sieve of Eratosthenes | `sieve/` (coming) | cross out multiples from p*p | O(n log log n) | O(n) |
| Fast power | `fastpower/` (coming) | exponentiation by squaring (optionally modular) | O(log e) | O(1) |
| Modular inverse | `modularinverse/` (coming) | extended Euclid / Fermat's little theorem | O(log m) | O(1) |

Adding one: create `<algorithm>/` with the code, `index.js` and `README.md`, then add
`export * from './<algorithm>/index.js';` to this folder's [`index.js`](index.js) and turn its row
above into a link. See "Adding a lesson" in [`../../README.md`](../../README.md).
