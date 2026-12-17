// Package rabinkarp implements Rabin-Karp string matching: compare cheap
// rolling hashes of each text window with the pattern's hash, and only
// compare characters when the hashes agree.
//
// Author: Animesh Kumar Dubey
package rabinkarp

import "errors"

// ErrEmptyPattern is returned for an empty pattern.
var ErrEmptyPattern = errors.New("pattern must not be empty")

// Base and Mod define the polynomial hash shared by every language of the
// tutorial: h(s) = (s[0]*Base^(m-1) + ... + s[m-1]) mod Mod. Base 256 is the
// byte alphabet; Mod is a large prime so collisions are rare. With these
// values every intermediate result (< Mod*256 + 255) also fits in a float64
// exactly, which the R and JavaScript versions rely on.
const (
	Base int64 = 256
	Mod  int64 = 1_000_000_007
)

// RabinKarpHash returns the hash of s, computed with Horner's rule:
// h = (h*Base + byte) mod Mod for each byte. "" hashes to 0.
//
// Complexity: O(len(s)) time, O(1) space.
func RabinKarpHash(s string) int64 {
	var h int64
	for i := 0; i < len(s); i++ {
		h = (h*Base + int64(s[i])) % Mod
	}
	return h
}

// RabinKarpSearch returns every start index (ascending, overlapping matches
// included) where pattern occurs in text; see the naive lesson for the
// shared contract.
//
// It slides a window of len(pattern) bytes over text, updating its hash in
// O(1): remove the outgoing byte's contribution (byte * Base^(m-1)), shift
// by multiplying with Base, add the incoming byte. Go's % keeps the sign of
// the dividend, so the subtraction is normalised back into [0, Mod) before
// going on.
//
// Equal hashes are only CANDIDATES: two different strings can share a hash,
// so every candidate is verified byte by byte before it is reported.
//
// Complexity: O(n + m) expected time, O(n*m) worst case (every window a
// candidate); O(1) extra space besides the output.
func RabinKarpSearch(text, pattern string) ([]int, error) {
	if pattern == "" {
		return nil, ErrEmptyPattern
	}
	out := []int{}
	for _, i := range candidates(text, pattern) {
		if text[i:i+len(pattern)] == pattern { // verify: a hash hit may be a collision
			out = append(out, i)
		}
	}
	return out, nil
}

// RabinKarpCandidates returns the start indices whose window hash equals the
// pattern's hash, WITHOUT verifying them. It exists to show why verification
// is needed: the result can include false positives. An empty pattern is an
// error, as for RabinKarpSearch.
//
// Complexity: O(n + m) time.
func RabinKarpCandidates(text, pattern string) ([]int, error) {
	if pattern == "" {
		return nil, ErrEmptyPattern
	}
	return candidates(text, pattern), nil
}

// candidates is the rolling-hash scan shared by both exported searches.
func candidates(text, pattern string) []int {
	n, m := len(text), len(pattern)
	out := []int{}
	if m > n {
		return out
	}
	high := int64(1) // Base^(m-1) mod Mod: the weight of the window's first byte
	for i := 1; i < m; i++ {
		high = high * Base % Mod
	}
	ph, th := RabinKarpHash(pattern), RabinKarpHash(text[:m])
	for i := 0; i+m <= n; i++ {
		if th == ph {
			out = append(out, i)
		}
		if i+m < n {
			th = (th - int64(text[i])*high%Mod + Mod) % Mod // drop text[i]; keep it in [0, Mod)
			th = (th*Base + int64(text[i+m])) % Mod         // shift and add text[i+m]
		}
	}
	return out
}
