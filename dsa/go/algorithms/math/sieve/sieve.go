// Package sieve lists the primes up to n with the sieve of Eratosthenes.
//
// Author: Animesh Kumar Dubey
package sieve

// Sieve returns every prime p <= n in ascending order; an empty, non-nil
// slice for n < 2 (negative n included, so nothing is allocated for it).
//
// Start with every number 2..n marked prime. For each p with p*p <= n that is
// still marked, cross out p*p, p*p+p, ... Starting at p*p is enough because
// any smaller multiple k*p (k < p) has a prime factor below p and was already
// crossed out. Stopping at sqrt(n) is enough because every composite <= n
// has a prime factor <= sqrt(n).
//
// Complexity: O(n log log n) time, O(n) space.
func Sieve(n int) []int {
	primes := []int{}
	if n < 2 {
		return primes
	}
	composite := make([]bool, n+1) // index i means the number i; i <= n is included
	for p := 2; p*p <= n; p++ {
		if composite[p] {
			continue
		}
		for q := p * p; q <= n; q += p {
			composite[q] = true
		}
	}
	for i := 2; i <= n; i++ {
		if !composite[i] {
			primes = append(primes, i)
		}
	}
	return primes
}
