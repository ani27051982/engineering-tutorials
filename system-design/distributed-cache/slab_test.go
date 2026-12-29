// Unit tests for slab.go and the memory-bounded Store: size classes,
// the byte limit, per-class eviction, large items, rejection and page
// reassignment.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"
)

func smallMem(automove bool) MemoryConfig {
	return MemoryConfig{MaxBytes: 64 << 10, PageBytes: 8 << 10, MinChunk: 96, GrowthFactor: 1.25, Automove: automove}
}

func TestSlabClassesGrowByTheFactorUpToHalfAPage(t *testing.T) {
	tab := newSlabTable(smallMem(false))
	sizes := []int64{}
	for _, c := range tab.classes {
		sizes = append(sizes, c.chunk)
	}
	if sizes[0] != 96 || sizes[1] != 120 || sizes[2] != 152 || sizes[len(sizes)-1] != 4096 {
		t.Fatalf("classes %v", sizes)
	}
	for i := 1; i < len(sizes)-1; i++ {
		if sizes[i]%8 != 0 || float64(sizes[i]) > float64(sizes[i-1])*1.25+8 {
			t.Fatalf("class %d: %v", i, sizes)
		}
	}
	if ci, n := tab.classFor(100); tab.classes[ci].chunk != 120 || n != 1 {
		t.Fatalf("100 bytes -> chunk %d x %d", tab.classes[ci].chunk, n)
	}
	// A large item is a chain of half-page chunks.
	if ci, n := tab.classFor(7000); ci != len(tab.classes)-1 || n != 2 {
		t.Fatalf("7000 bytes -> class %d x %d", ci, n)
	}
}

func TestMemoryStoreStaysWithinMaxBytesAndCountsFragmentation(t *testing.T) {
	s := NewMemoryStore(smallMem(false), NewFakeClock(t0))
	for i := 0; i < 2000; i++ {
		if err := s.Put(fmt.Sprintf("k%04d", i), strings.Repeat("x", 47), 1, 0); err != nil {
			t.Fatal(err)
		}
	}
	st := s.Stats()
	// 5 + 47 + 48 = 100 bytes per item, stored in 120-byte chunks.
	if st.ChunkBytes > st.MaxBytes || st.Evictions == 0 || st.MaxBytes != 64<<10 {
		t.Fatalf("stats %+v", st)
	}
	if st.ItemBytes != int64(st.Keys)*100 || st.ChunkBytes != int64(st.Keys)*120 {
		t.Fatalf("item %d chunk %d keys %d", st.ItemBytes, st.ChunkBytes, st.Keys)
	}
	// 8 pages of 8 KiB, 68 chunks of 120 bytes per page.
	if st.Keys != 8*68 || st.PagesAssigned != 8 {
		t.Fatalf("keys %d pages %d", st.Keys, st.PagesAssigned)
	}
}

func TestMemoryStoreEvictsWithinTheItemsOwnClass(t *testing.T) {
	cfg := smallMem(false)
	s := NewMemoryStore(cfg, NewFakeClock(t0))
	// One page of big items first, then small items fill the rest.
	for i := 0; i < 2; i++ {
		_ = s.Put(fmt.Sprintf("big%d", i), strings.Repeat("b", 4000), 1, 0)
	}
	for i := 0; i < 5000; i++ {
		_ = s.Put(fmt.Sprintf("s%04d", i), "v", 1, 0)
	}
	// The small items evicted each other, never the big ones.
	for i := 0; i < 2; i++ {
		if _, ok := s.Get(fmt.Sprintf("big%d", i)); !ok {
			t.Fatalf("big%d evicted by a small item", i)
		}
	}
	if classes := s.SlabClasses(); len(classes) != 2 {
		t.Fatalf("classes %+v", classes)
	}
}

func TestTooLargeIsRejectedAndRemovesTheOldCopy(t *testing.T) {
	s := NewMemoryStore(smallMem(false), NewFakeClock(t0))
	_ = s.Put("k", "small", 1, 0)
	err := s.Put("k", strings.Repeat("x", 9000), 2, 0)
	if !errors.Is(err, ErrTooLarge) || !IsRefusal(err) {
		t.Fatalf("err %v", err)
	}
	if _, ok := s.Get("k"); ok {
		t.Fatal("old value still served after a refused update")
	}
	if s.Stats().Rejected != 1 {
		t.Fatalf("stats %+v", s.Stats())
	}
}

func TestLargeItemTakesTwoHalfPageChunks(t *testing.T) {
	s := NewMemoryStore(smallMem(false), NewFakeClock(t0))
	if err := s.Put("big", strings.Repeat("x", 6000), 1, 0); err != nil {
		t.Fatal(err)
	}
	st := s.Stats()
	if st.ChunkBytes != 8192 || st.ItemBytes != 6000+3+ItemOverhead {
		t.Fatalf("stats %+v", st)
	}
}

// Slab calcification: once every page belongs to the small class, a
// medium item has nowhere to go unless pages can move between classes.
func TestCalcificationNeedsAutomove(t *testing.T) {
	for _, automove := range []bool{false, true} {
		s := NewMemoryStore(smallMem(automove), NewFakeClock(t0))
		for i := 0; i < 2000; i++ {
			_ = s.Put(fmt.Sprintf("s%04d", i), "v", 1, 0)
		}
		err := s.Put("medium", strings.Repeat("m", 500), 1, 0)
		switch {
		case !automove && !errors.Is(err, ErrOutOfMemory):
			t.Fatalf("without automove: err %v", err)
		case automove && err != nil:
			t.Fatalf("with automove: %v", err)
		case automove && s.Stats().PageMoves != 1:
			t.Fatalf("page moves %d", s.Stats().PageMoves)
		}
	}
}

func TestAutomoveTakesThePageWithTheOldestTail(t *testing.T) {
	s := NewMemoryStore(smallMem(true), NewFakeClock(t0))
	// Fill with medium items (old), then small ones (new); then more
	// small ones should take pages from the medium class, whose tail is
	// older, rather than evict recent small items.
	for i := 0; i < 100; i++ {
		_ = s.Put(fmt.Sprintf("m%03d", i), strings.Repeat("m", 500), 1, 0)
	}
	before := len(s.SlabClasses())
	for i := 0; i < 600; i++ {
		_ = s.Put(fmt.Sprintf("s%04d", i), "v", 1, 0)
	}
	if s.Stats().PageMoves == 0 || before != 1 {
		t.Fatalf("page moves %d, classes before %d", s.Stats().PageMoves, before)
	}
	if _, ok := s.Get("s0599"); !ok {
		t.Fatal("newest small item missing")
	}
}

func TestMemoryStoreKeepsVersionsTTLAndWipe(t *testing.T) {
	clk := NewFakeClock(t0)
	s := NewMemoryStore(smallMem(false), clk)
	_ = s.Put("k", "v2", 2, time.Second)
	if err := s.Put("k", "v1", 1, 0); !errors.Is(err, ErrStaleVersion) {
		t.Fatalf("err %v", err)
	}
	if got := s.Keys(); len(got) != 1 || got[0] != "k" {
		t.Fatalf("keys %v", got)
	}
	clk.Advance(time.Second)
	if _, ok := s.Get("k"); ok {
		t.Fatal("served after TTL")
	}
	_ = s.Put("a", "1", 1, 0)
	s.Wipe()
	if s.Stats().Keys != 0 || s.Stats().ChunkBytes != 0 {
		t.Fatalf("after wipe %+v", s.Stats())
	}
}

func TestSnapshotIsMostRecentFirstAndApplyKeepsExpiry(t *testing.T) {
	clk := NewFakeClock(t0)
	s := NewStore(10, clk)
	s.Set("a", "1", 1, time.Minute)
	s.Set("b", "2", 1, 0)
	s.Get("a")
	snap := s.Snapshot(0)
	if len(snap) != 2 || snap[0].Key != "a" || snap[1].Key != "b" {
		t.Fatalf("snapshot %+v", snap)
	}
	if len(s.Snapshot(1)) != 1 {
		t.Fatal("limit ignored")
	}
	other := NewStore(10, clk)
	if err := other.Apply("a", snap[0].Entry); err != nil {
		t.Fatal(err)
	}
	clk.Advance(time.Minute)
	if _, ok := other.Get("a"); ok {
		t.Fatal("copied entry outlived its original expiry")
	}
	// An entry that already expired is not copied at all.
	if err := other.Apply("x", Entry{Value: "old", Version: 1, ExpiresAt: t0}); err != nil || other.Stats().Keys != 0 {
		t.Fatalf("err %v keys %d", err, other.Stats().Keys)
	}
}

func TestMemoryLimitBelowOnePageStillHoldsItems(t *testing.T) {
	for _, limit := range []int64{512 << 10, 1000, 1} {
		s := NewMemoryStore(MemoryConfig{MaxBytes: limit}, nil)
		if err := s.Put("k", "v", 1, 0); err != nil {
			t.Fatalf("%d bytes: %v", limit, err)
		}
		if st := s.Stats(); st.ChunkBytes > st.MaxBytes {
			t.Fatalf("stats %+v", st)
		}
	}
}
