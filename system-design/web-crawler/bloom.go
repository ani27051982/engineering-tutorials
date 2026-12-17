// URL-seen test at scale: a Bloom filter in memory in front of an exact
// store, partitioned by host so a host's slice can move between crawler
// nodes.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"hash/fnv"
	"math"
	"sort"
)

// BloomFilter is a fixed-size set that answers "definitely not added" or
// "probably added". It never forgets and never gives a false negative; the
// price of its small size is a false positive rate that grows as it fills.
//
// m bits and k hash functions; the k positions of a key come from two
// 64-bit hashes (Kirsch and Mitzenmacher, "Less Hashing, Same
// Performance"): position i is h1 + i*h2 mod m. With n keys added the
// false positive rate is about (1 - e^(-k n / m))^k, smallest when
// k = (m / n) ln 2. At 10 bits per key that is k = 7 and about 0.8%.
type BloomFilter struct {
	bits []uint64
	m    uint64
	k    int
	n    int
}

// NewBloomFilter sizes a filter for expected keys at bitsPerKey bits each,
// with the optimal number of hash functions.
func NewBloomFilter(expected int, bitsPerKey float64) *BloomFilter {
	if expected < 1 {
		expected = 1
	}
	if bitsPerKey < 1 {
		bitsPerKey = 1
	}
	m := uint64(math.Ceil(float64(expected) * bitsPerKey))
	k := int(math.Round(bitsPerKey * math.Ln2))
	if k < 1 {
		k = 1
	}
	return NewBloomFilterBits(m, k)
}

// NewBloomFilterFor sizes a filter for expected keys and a target false
// positive rate p (0 < p < 1): bitsPerKey = -ln(p) / (ln 2)^2.
func NewBloomFilterFor(expected int, p float64) *BloomFilter {
	return NewBloomFilter(expected, -math.Log(p)/(math.Ln2*math.Ln2))
}

// NewBloomFilterBits builds a filter of m bits and k hash functions.
func NewBloomFilterBits(m uint64, k int) *BloomFilter {
	if m < 64 {
		m = 64
	}
	if k < 1 {
		k = 1
	}
	return &BloomFilter{bits: make([]uint64, (m+63)/64), m: m, k: k}
}

func bloomHashes(key string) (uint64, uint64) {
	h := fnv.New64a()
	_, _ = h.Write([]byte(key))
	h1 := mix64(h.Sum64())
	h2 := mix64(h1^0x9e3779b97f4a7c15) | 1 // odd, so the k positions differ
	return h1, h2
}

// Add inserts key.
func (b *BloomFilter) Add(key string) {
	h1, h2 := bloomHashes(key)
	for i := 0; i < b.k; i++ {
		p := (h1 + uint64(i)*h2) % b.m
		b.bits[p/64] |= 1 << (p % 64)
	}
	b.n++
}

// MayContain is false when key was certainly never added, true when it
// probably was.
func (b *BloomFilter) MayContain(key string) bool {
	h1, h2 := bloomHashes(key)
	for i := 0; i < b.k; i++ {
		p := (h1 + uint64(i)*h2) % b.m
		if b.bits[p/64]&(1<<(p%64)) == 0 {
			return false
		}
	}
	return true
}

// Bits is m, K the number of hash functions, Added the number of Add calls.
func (b *BloomFilter) Bits() uint64 { return b.m }
func (b *BloomFilter) K() int       { return b.k }
func (b *BloomFilter) Added() int   { return b.n }

// Bytes is the memory the bit array takes.
func (b *BloomFilter) Bytes() int { return len(b.bits) * 8 }

// ExpectedFPR is the textbook false positive rate after n keys.
func (b *BloomFilter) ExpectedFPR(n int) float64 {
	return math.Pow(1-math.Exp(-float64(b.k)*float64(n)/float64(b.m)), float64(b.k))
}

// SeenStats counts how the URL-seen test answered.
type SeenStats struct {
	Checks         int `json:"checks"`
	BloomNegatives int `json:"bloom_negatives"` // "certainly new": no store read needed
	StoreLookups   int `json:"store_lookups"`   // Bloom said "maybe": the exact store was read
	TrueRepeats    int `json:"true_repeats"`    // the store confirmed the URL was seen
	FalsePositives int `json:"false_positives"` // the store showed the Bloom filter was wrong
	LostURLs       int `json:"lost_urls"`       // BloomOnly: new URLs wrongly dropped
}

// SeenTest is the URL-seen test of a large crawler: a Bloom filter in
// memory answers most checks, and an exact store (on disk in production,
// a sorted file or an LSM tree of 8-byte URL fingerprints) is read only
// when the filter says "maybe". New URLs are the common case on a
// growing crawl and need no read at all; the filter turns a disk read per
// discovered link into a disk read per repeat or false positive.
//
// The exact store is kept per host, so the slice of one host can be
// handed to another crawler node when the host moves (ExportHost,
// ImportHost). Bloom bits cannot be removed, which is harmless: a stale
// bit only costs an extra store read.
//
// BloomOnly skips the store, as some crawlers do to save the disk. Then a
// false positive is a page that is never crawled: the crawl silently
// loses about FPR of every new URL (TestBloomOnlyLosesURLs).
type SeenTest struct {
	bloom     *BloomFilter
	exact     map[string]map[string]struct{} // host -> URLs
	urls      int
	BloomOnly bool
	Stats     SeenStats
}

// NewSeenTest builds a seen test whose filter is sized for expected URLs
// at bitsPerURL bits each.
func NewSeenTest(expected int, bitsPerURL float64) *SeenTest {
	return &SeenTest{bloom: NewBloomFilter(expected, bitsPerURL), exact: map[string]map[string]struct{}{}}
}

// Add records u (a normalised URL) and reports whether it was new.
func (s *SeenTest) Add(u string) bool {
	s.Stats.Checks++
	if !s.bloom.MayContain(u) {
		s.Stats.BloomNegatives++
		s.bloom.Add(u)
		s.store(u)
		return true
	}
	if s.BloomOnly {
		if !s.has(u) { // only the test knows; a real BloomOnly crawler cannot tell
			s.Stats.LostURLs++
		}
		return false
	}
	s.Stats.StoreLookups++
	if s.has(u) {
		s.Stats.TrueRepeats++
		return false
	}
	s.Stats.FalsePositives++
	s.store(u)
	return true
}

// Contains reports whether u was added (exactly).
func (s *SeenTest) Contains(u string) bool { return s.has(u) }

func (s *SeenTest) has(u string) bool {
	_, ok := s.exact[HostOf(u)][u]
	return ok
}

func (s *SeenTest) store(u string) {
	h := HostOf(u)
	m := s.exact[h]
	if m == nil {
		m = map[string]struct{}{}
		s.exact[h] = m
	}
	if _, ok := m[u]; !ok {
		m[u] = struct{}{}
		s.urls++
	}
}

// Len is the number of distinct URLs in the exact store.
func (s *SeenTest) Len() int { return s.urls }

// Filter exposes the Bloom filter (for sizes and rates).
func (s *SeenTest) Filter() *BloomFilter { return s.bloom }

// ExportHost returns the host's URLs in sorted order, for a hand-off.
func (s *SeenTest) ExportHost(host string) []string {
	out := make([]string, 0, len(s.exact[host]))
	for u := range s.exact[host] {
		out = append(out, u)
	}
	sort.Strings(out)
	return out
}

// ImportHost adds URLs received in a hand-off (to the filter and the store).
func (s *SeenTest) ImportHost(urls []string) {
	for _, u := range urls {
		if !s.has(u) {
			s.bloom.Add(u)
			s.store(u)
		}
	}
}

// DropHost forgets the host's exact slice after it moved away.
func (s *SeenTest) DropHost(host string) {
	s.urls -= len(s.exact[host])
	delete(s.exact, host)
}
