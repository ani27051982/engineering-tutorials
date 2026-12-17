// Unit tests for bloom.go: no false negatives, the measured false positive
// rate against the formula, and the Bloom-plus-store seen test.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"fmt"
	"math"
	"testing"
)

func urlN(i int) string { return fmt.Sprintf("http://h%d.test/p/%d", i%97, i) }

func TestBloomFilterHasNoFalseNegatives(t *testing.T) {
	b := NewBloomFilter(10_000, 8)
	for i := 0; i < 10_000; i++ {
		b.Add(urlN(i))
	}
	for i := 0; i < 10_000; i++ {
		if !b.MayContain(urlN(i)) {
			t.Fatalf("false negative for %s", urlN(i))
		}
	}
	if b.K() != 6 || b.Bits() != 80_000 || b.Bytes() != 10_000 {
		t.Fatalf("k %d bits %d bytes %d", b.K(), b.Bits(), b.Bytes())
	}
}

func TestBloomFilterFalsePositiveRateMatchesTheFormula(t *testing.T) {
	const n = 20_000
	for _, bpk := range []float64{4, 8, 12} {
		b := NewBloomFilter(n, bpk)
		for i := 0; i < n; i++ {
			b.Add(urlN(i))
		}
		fp := 0
		for i := n; i < 2*n; i++ {
			if b.MayContain(urlN(i)) {
				fp++
			}
		}
		got, want := float64(fp)/n, b.ExpectedFPR(n)
		if math.Abs(got-want) > 0.25*want+0.0005 {
			t.Fatalf("%v bits/key: measured %.4f, formula %.4f", bpk, got, want)
		}
	}
}

func TestBloomFilterForTargetRate(t *testing.T) {
	b := NewBloomFilterFor(1000, 0.01)
	if b.K() != 7 || b.Bits() != 9586 {
		t.Fatalf("k %d bits %d", b.K(), b.Bits())
	}
}

func TestSeenTestReadsTheStoreOnlyOnMaybe(t *testing.T) {
	s := NewSeenTest(1000, 10)
	for i := 0; i < 1000; i++ {
		if !s.Add(urlN(i)) {
			t.Fatalf("%s reported as seen", urlN(i))
		}
	}
	for i := 0; i < 1000; i++ {
		if s.Add(urlN(i)) {
			t.Fatalf("%s reported as new twice", urlN(i))
		}
	}
	st := s.Stats
	if st.Checks != 2000 || st.TrueRepeats != 1000 || st.BloomNegatives+st.FalsePositives != 1000 {
		t.Fatalf("stats %+v", st)
	}
	// Only repeats and false positives read the store: about 1% of the new URLs.
	if st.StoreLookups != st.TrueRepeats+st.FalsePositives || st.FalsePositives > 30 {
		t.Fatalf("stats %+v", st)
	}
	if s.Len() != 1000 {
		t.Fatalf("len %d", s.Len())
	}
}

// The anomaly the exact store prevents: with the filter alone, every false
// positive is a page the crawler never fetches.
func TestBloomOnlyLosesURLs(t *testing.T) {
	exact, only := NewSeenTest(5000, 4), NewSeenTest(5000, 4)
	only.BloomOnly = true
	newExact, newOnly := 0, 0
	for i := 0; i < 5000; i++ {
		if exact.Add(urlN(i)) {
			newExact++
		}
		if only.Add(urlN(i)) {
			newOnly++
		}
	}
	if newExact != 5000 {
		t.Fatalf("with the store every URL is new once, got %d", newExact)
	}
	if only.Stats.LostURLs == 0 || newOnly+only.Stats.LostURLs != 5000 {
		t.Fatalf("bloom only: new %d lost %d", newOnly, only.Stats.LostURLs)
	}
}

func TestSeenTestHandsOffAHost(t *testing.T) {
	a, b := NewSeenTest(100, 10), NewSeenTest(100, 10)
	a.Add("http://x.test/1")
	a.Add("http://x.test/2")
	a.Add("http://y.test/1")
	moved := a.ExportHost("x.test")
	if len(moved) != 2 || moved[0] != "http://x.test/1" {
		t.Fatalf("export %v", moved)
	}
	b.ImportHost(moved)
	a.DropHost("x.test")
	if b.Add("http://x.test/2") || !b.Contains("http://x.test/1") || a.Len() != 1 || b.Len() != 2 {
		t.Fatalf("hand-off broken: a %d b %d", a.Len(), b.Len())
	}
}
