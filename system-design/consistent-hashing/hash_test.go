// Unit tests for hash.go in the consistent-hashing package.
//
// Author: Animesh Kumar Dubey

package chash

import "testing"

// The diagram script (tools/diagrams/consistent-hashing.py) re-implements
// Hash32 in Python, and load-balancing/consistenthash.go uses the same
// function. Pinning known values keeps all three in step.
func TestHash32KnownValues(t *testing.T) {
	for s, want := range map[string]uint32{"": 0xab3e7c0b, "a#0": 0x87484091, "key-0": 0xf4b7e6b1} {
		if got := Hash32(s); got != want {
			t.Fatalf("Hash32(%q) = %#x, want %#x", s, got, want)
		}
	}
}

func TestHash64KnownValues(t *testing.T) {
	for s, want := range map[string]uint64{"": 0xefd01f60ba992926, "key-0": 0x18137ad031db6589} {
		if got := Hash64(s); got != want {
			t.Fatalf("Hash64(%q) = %#x, want %#x", s, got, want)
		}
	}
}

func TestHashesDifferForNeighbouringKeys(t *testing.T) {
	if Hash32("user-1") == Hash32("user-2") || Hash64("user-1") == Hash64("user-2") {
		t.Fatal("neighbouring keys collide")
	}
}

// Without the finaliser, FNV-1a of "a#0".."a#39" differ mostly in low bits
// and cluster on the ring. With it every quarter of the ring gets points.
func TestHash32SpreadsSimilarStrings(t *testing.T) {
	var quarter [4]int
	for i := 0; i < 40; i++ {
		quarter[Hash32("a#"+itoa(i))>>30]++
	}
	for q, n := range quarter {
		if n < 4 {
			t.Fatalf("quarter %d of the ring got %d of 40 points: %v", q, n, quarter)
		}
	}
}

func itoa(i int) string {
	if i < 10 {
		return string(rune('0' + i))
	}
	return itoa(i/10) + string(rune('0'+i%10))
}
