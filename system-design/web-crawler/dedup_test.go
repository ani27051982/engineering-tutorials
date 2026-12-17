// Unit tests for dedup.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"strings"
	"testing"

	"tutorials/system-design/web-crawler/internal/testsite"
)

func TestContentHashIgnoresCaseAndWhitespace(t *testing.T) {
	if ContentHash("Hello   World\n") != ContentHash("hello world") {
		t.Fatal("whitespace and case must not matter")
	}
	if ContentHash("hello world") == ContentHash("hello there") {
		t.Fatal("different text, same hash")
	}
	if len(ContentHash("")) != 64 {
		t.Fatal("SHA-256 hex is 64 characters")
	}
}

func TestWords(t *testing.T) {
	got := strings.Join(Words("It's 2 o'clock, Déjà-vu!"), "|")
	if got != "it|s|2|o|clock|déjà|vu" {
		t.Fatal(got)
	}
}

var para = testsite.PostOne

func TestSimHashSimilarTextsAreClose(t *testing.T) {
	a := SimHash(para)
	if a != SimHash(para) {
		t.Fatal("not deterministic")
	}
	if d := HammingDistance(a, SimHash(strings.ToUpper(para))); d != 0 {
		t.Fatalf("case changed the fingerprint by %d bits", d)
	}
	near := HammingDistance(a, SimHash(para+" Printed on 1 December."))
	far := HammingDistance(a, SimHash("A completely different text about cooking pasta with tomatoes, garlic, olive oil and fresh basil leaves."))
	if near > 3 || far < 10 {
		t.Fatalf("near=%d far=%d", near, far)
	}
	if SimHash("") != 0 {
		t.Fatal("no words: no bits set")
	}
}

func TestHammingDistance(t *testing.T) {
	if HammingDistance(0, 0) != 0 || HammingDistance(0, ^uint64(0)) != 64 || HammingDistance(0b1011, 0b0001) != 2 {
		t.Fatal("hamming")
	}
}

func TestNearDupIndexFindsWithinK(t *testing.T) {
	x := NewNearDupIndex(3)
	base := uint64(0xF0F0_1234_ABCD_0F0F)
	x.Add("a", base)
	x.Add("b", ^base)
	for flips, want := range map[uint64]bool{
		0:                            true,
		1 << 63:                      true,
		1<<0 | 1<<17 | 1<<40:         true,  // 3 bits in 3 different bands
		1<<0 | 1<<1 | 1<<2:           true,  // 3 bits in one band: other bands match
		1<<0 | 1<<17 | 1<<33 | 1<<50: false, // 4 bits: beyond k
	} {
		id, d, ok := x.Find(base ^ flips)
		if ok != want || (ok && (id != "a" || d != HammingDistance(0, flips))) {
			t.Errorf("flips %x: id=%q d=%d ok=%v", flips, id, d, ok)
		}
	}
	if x.Len() != 2 {
		t.Fatal(x.Len())
	}
}

func TestNearDupIndexPrefersClosestThenEarliest(t *testing.T) {
	x := NewNearDupIndex(3)
	x.Add("two-bits", 0b11)
	x.Add("one-bit", 0b1)
	x.Add("one-bit-later", 0b10)
	if id, d, _ := x.Find(0); id != "one-bit" || d != 1 {
		t.Fatalf("%s %d", id, d)
	}
}

func TestNearDupIndexBandsCoverAllBits(t *testing.T) {
	for _, k := range []int{-1, 0, 1, 2, 3, 4, 6, 63, 100} {
		x := NewNearDupIndex(k)
		total := uint(0)
		for _, b := range x.bands {
			total += b.width
		}
		if total != 64 {
			t.Errorf("k=%d bands cover %d bits", k, total)
		}
		x.Add("a", 42)
		if id, _, ok := x.Find(42); !ok || id != "a" {
			t.Errorf("k=%d cannot find an identical fingerprint", k)
		}
	}
}
