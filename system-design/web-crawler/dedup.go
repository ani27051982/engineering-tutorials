// Duplicate page detection: SHA-256 content hashes for exact copies and SimHash
// fingerprints with a banded index for near duplicates.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"crypto/sha256"
	"encoding/hex"
	"hash/fnv"
	"math/bits"
	"strings"
	"unicode"
)

// ContentHash is the fingerprint for exact duplicates: SHA-256 of the
// page's visible text after lower-casing and collapsing whitespace. Mirrors
// and copies of a page (same text under another URL) share it, even when
// their HTML differs in markup or whitespace.
func ContentHash(text string) string {
	sum := sha256.Sum256([]byte(strings.Join(strings.Fields(strings.ToLower(text)), " ")))
	return hex.EncodeToString(sum[:])
}

// Words splits text into lower-case words of letters and digits. It is the
// feature extractor for SimHash.
func Words(text string) []string {
	return strings.FieldsFunc(strings.ToLower(text), func(r rune) bool {
		return !unicode.IsLetter(r) && !unicode.IsDigit(r)
	})
}

// SimHash is Charikar's similarity hash, the near-duplicate fingerprint
// Google described for its crawler (Manku, Jain and Das Sarma, WWW 2007).
//
// Every word is hashed to 64 bits; for each bit position the word adds its
// weight (its count in the text) if the bit is 1 and subtracts it if 0. The
// fingerprint has a 1 wherever the total is positive. Similar texts share
// most words, so most totals keep their sign and the fingerprints differ in
// only a few bits, unlike SHA-256 where one changed word flips half of them.
func SimHash(text string) uint64 {
	counts := map[string]int{}
	for _, w := range Words(text) {
		counts[w]++
	}
	var v [64]int
	for w, n := range counts {
		h := fnv.New64a()
		_, _ = h.Write([]byte(w))
		x := mix64(h.Sum64())
		for b := 0; b < 64; b++ {
			if x&(1<<uint(b)) != 0 {
				v[b] += n
			} else {
				v[b] -= n
			}
		}
	}
	var fp uint64
	for b := 0; b < 64; b++ {
		if v[b] > 0 {
			fp |= 1 << uint(b)
		}
	}
	return fp
}

// mix64 is the splitmix64 finaliser. FNV-1a on short words leaves the high
// bits poorly mixed, and SimHash needs every bit to be a fair coin.
func mix64(x uint64) uint64 {
	x ^= x >> 30
	x *= 0xbf58476d1ce4e5b9
	x ^= x >> 27
	x *= 0x94d049bb133111eb
	x ^= x >> 31
	return x
}

// HammingDistance is the number of bits in which a and b differ.
func HammingDistance(a, b uint64) int { return bits.OnesCount64(a ^ b) }

// NearDupIndex finds a stored fingerprint within K bits of a new one
// without comparing against every stored page.
//
// The trick (from the Manku et al. paper): split the 64 bits into K+1 bands.
// If two fingerprints differ in at most K bits, those K bits can touch at
// most K bands, so at least one band is identical. Index every fingerprint
// under each of its bands and compare only with fingerprints that share a
// band. For K = 3 that is 4 bands of 16 bits.
type NearDupIndex struct {
	k     int
	bands []bandSpec
	table []map[uint64][]int // per band: band value -> entry indexes
	ids   []string
	fps   []uint64
}

type bandSpec struct{ shift, width uint }

// NewNearDupIndex returns an index that reports fingerprints within k bits
// (0 <= k <= 63). k = 3 is the value the paper found right for 64-bit
// fingerprints of web pages.
func NewNearDupIndex(k int) *NearDupIndex {
	if k < 0 {
		k = 0
	}
	if k > 63 {
		k = 63
	}
	n := k + 1
	idx := &NearDupIndex{k: k, table: make([]map[uint64][]int, n)}
	shift := uint(0)
	for i := 0; i < n; i++ {
		width := uint(64 / n)
		if i < 64%n { // spread the remainder so every bit is in a band
			width++
		}
		idx.bands = append(idx.bands, bandSpec{shift, width})
		idx.table[i] = map[uint64][]int{}
		shift += width
	}
	return idx
}

func (b bandSpec) of(fp uint64) uint64 {
	if b.width == 64 {
		return fp
	}
	return (fp >> b.shift) & (1<<b.width - 1)
}

// Find returns the stored id closest to fp within K bits (the earliest added
// on a tie) and its distance.
func (x *NearDupIndex) Find(fp uint64) (id string, distance int, ok bool) {
	best := -1
	bestDist := x.k + 1
	for i, b := range x.bands {
		for _, e := range x.table[i][b.of(fp)] {
			d := HammingDistance(fp, x.fps[e])
			if d < bestDist || (d == bestDist && e < best) {
				best, bestDist = e, d
			}
		}
	}
	if best < 0 {
		return "", 0, false
	}
	return x.ids[best], bestDist, true
}

// Add stores fp under id.
func (x *NearDupIndex) Add(id string, fp uint64) {
	e := len(x.ids)
	x.ids = append(x.ids, id)
	x.fps = append(x.fps, fp)
	for i, b := range x.bands {
		v := b.of(fp)
		x.table[i][v] = append(x.table[i][v], e)
	}
}

// Len is the number of stored fingerprints.
func (x *NearDupIndex) Len() int { return len(x.ids) }
