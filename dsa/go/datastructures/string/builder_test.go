// Unit tests for builder.go in the string package.
//
// Author: Animesh Kumar Dubey

package string

import (
	"errors"
	"math"
	"math/rand"
	"strings"
	"testing"
	"time"
)

func TestBuilderStartsAt16(t *testing.T) {
	b := NewBuilder()
	if b.Length() != 0 || b.Capacity() != InitialBuilderCapacity || b.String() != "" {
		t.Fatal("fresh builder state")
	}
}

func TestBuilderGrowthDoublesUntilItFits(t *testing.T) {
	b := NewBuilder()
	b.Append(strings.Repeat("x", 16)) // exactly fits
	if b.Capacity() != 16 {
		t.Fatalf("capacity %d after 16 chars", b.Capacity())
	}
	b.Append("y") // 17 > 16: doubles once
	if b.Capacity() != 32 {
		t.Fatalf("capacity %d after 17 chars", b.Capacity())
	}
	b.Append(strings.Repeat("z", 100)) // 117: 32 -> 64 -> 128
	if b.Capacity() != 128 || b.Length() != 117 {
		t.Fatalf("capacity %d length %d", b.Capacity(), b.Length())
	}
	b.Clear()
	if b.Capacity() != 128 || b.Length() != 0 {
		t.Fatal("Clear must keep the capacity")
	}
}

func TestNewCapacityStopsWhereDoublingWouldWrap(t *testing.T) {
	half := math.MaxInt/2 + 1 // the largest power of two: doubled, it wraps
	for _, c := range []struct{ current, needed, want int }{
		{16, 0, 16},
		{16, 16, 16},
		{16, 17, 32},
		{16, half, half},
		{16, half + 1, half + 1}, // not half*2, which is negative, nor then 0 for ever
		{half, math.MaxInt, math.MaxInt},
	} {
		got := make(chan int, 1)
		go func() { got <- newCapacity(c.current, c.needed) }()
		select {
		case capacity := <-got:
			if capacity != c.want {
				t.Errorf("newCapacity(%d, %d) = %d, want %d", c.current, c.needed, capacity, c.want)
			}
		case <-time.After(5 * time.Second):
			t.Fatalf("newCapacity(%d, %d) never returns", c.current, c.needed)
		}
	}
}

func TestBuilderInsertDeleteCharAt(t *testing.T) {
	b := NewBuilder()
	b.Append("held")
	if err := b.Insert(2, "llo wor"); err != nil || b.String() != "hello world" {
		t.Fatalf("Insert: %q, %v", b.String(), err)
	}
	if err := b.Insert(b.Length(), "!"); err != nil || b.String() != "hello world!" {
		t.Fatalf("Insert at the end: %q", b.String())
	}
	if err := b.Delete(5, 11); err != nil || b.String() != "hello!" {
		t.Fatalf("Delete: %q, %v", b.String(), err)
	}
	if err := b.Delete(2, 2); err != nil || b.String() != "hello!" {
		t.Fatal("an empty Delete changed the text")
	}
	if c, err := b.CharAt(1); c != 'e' || err != nil {
		t.Fatalf("CharAt(1) = %q, %v", c, err)
	}
	b.Reverse()
	if b.String() != "!olleh" {
		t.Fatalf("Reverse: %q", b.String())
	}
}

func TestBuilderErrorsChangeNothing(t *testing.T) {
	b := NewBuilder()
	b.Append("abc")
	if err := b.Insert(4, "x"); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Insert(4): %v", err)
	}
	if err := b.Insert(-1, "x"); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Insert(-1): %v", err)
	}
	for _, r := range [][2]int{{-1, 1}, {2, 1}, {0, 4}} {
		if err := b.Delete(r[0], r[1]); !errors.Is(err, ErrIndexOutOfRange) {
			t.Errorf("Delete(%d, %d): %v", r[0], r[1], err)
		}
	}
	for _, i := range []int{-1, 3} {
		if _, err := b.CharAt(i); !errors.Is(err, ErrIndexOutOfRange) {
			t.Errorf("CharAt(%d): %v", i, err)
		}
	}
	if b.String() != "abc" || b.Capacity() != 16 {
		t.Fatalf("a failed call changed the builder: %q", b.String())
	}
}

// TestBuilderAgainstStrings compares with plain string slicing on seeded
// random edits.
func TestBuilderAgainstStrings(t *testing.T) {
	rng := rand.New(rand.NewSource(15))
	b := NewBuilder()
	model := ""
	for step := 0; step < 2000; step++ {
		s := strings.Repeat(string(rune('a'+rng.Intn(26))), rng.Intn(4))
		switch rng.Intn(3) {
		case 0:
			b.Append(s)
			model += s
		case 1:
			i := rng.Intn(len(model) + 1)
			_ = b.Insert(i, s)
			model = model[:i] + s + model[i:]
		default:
			i := rng.Intn(len(model) + 1)
			j := i + rng.Intn(len(model)-i+1)
			_ = b.Delete(i, j)
			model = model[:i] + model[j:]
		}
		if b.String() != model || b.Capacity() < b.Length() {
			t.Fatalf("step %d: builder %q, model %q", step, b.String(), model)
		}
	}
}
