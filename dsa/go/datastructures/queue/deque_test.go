// Unit tests for deque.go in the queue package.
//
// Author: Animesh Kumar Dubey

package queue

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

// checkDequeInvariants verifies the circular-buffer invariants.
func checkDequeInvariants[T comparable](t *testing.T, d *Deque[T]) {
	t.Helper()
	capacity := len(d.buf)
	if capacity < InitialCapacity || capacity&(capacity-1) != 0 {
		t.Fatalf("capacity %d is not 4 times a power of two", capacity)
	}
	if d.head < 0 || d.head >= capacity || d.count < 0 || d.count > capacity {
		t.Fatalf("head %d count %d capacity %d", d.head, d.count, capacity)
	}
	var zero T
	for i := d.count; i < capacity; i++ { // the free slots
		if d.buf[d.slot(i)] != zero {
			t.Fatalf("free slot %d is not zero", d.slot(i))
		}
	}
}

func TestDequeEmpty(t *testing.T) {
	d := NewDeque[int]()
	for name, f := range map[string]func() (int, error){
		"PopFront": d.PopFront, "PopBack": d.PopBack, "PeekFront": d.PeekFront, "PeekBack": d.PeekBack,
	} {
		if _, err := f(); !errors.Is(err, ErrEmpty) {
			t.Errorf("%s: %v", name, err)
		}
	}
	if _, err := d.Get(0); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Get(0): %v", err)
	}
	if !d.IsEmpty() || d.Size() != 0 || d.Capacity() != 4 || d.ToSlice() == nil {
		t.Error("fresh deque state")
	}
}

func TestDequeGetBounds(t *testing.T) {
	d := NewDeque[int]()
	d.PushBack(10)
	d.PushFront(9)
	for _, i := range []int{-1, 2} {
		if _, err := d.Get(i); !errors.Is(err, ErrIndexOutOfRange) {
			t.Errorf("Get(%d): %v", i, err)
		}
	}
	if v, _ := d.Get(0); v != 9 {
		t.Errorf("Get(0) = %d", v)
	}
}

func TestDequePushFrontWrapsAndGrows(t *testing.T) {
	d := NewDeque[int]()
	for v := 5; v >= 0; v-- {
		d.PushFront(v)
		checkDequeInvariants(t, d)
	}
	if !slices.Equal(d.ToSlice(), []int{0, 1, 2, 3, 4, 5}) || d.Capacity() != 8 {
		t.Fatalf("ToSlice = %v capacity %d", d.ToSlice(), d.Capacity())
	}
}

func TestDequeCapacityNeverShrinks(t *testing.T) {
	d := NewDeque[int]()
	for v := 0; v < 9; v++ {
		d.PushBack(v)
	}
	for !d.IsEmpty() {
		_, _ = d.PopBack()
	}
	checkDequeInvariants(t, d)
	if d.Capacity() != 16 {
		t.Fatalf("capacity %d, want 16", d.Capacity())
	}
}

// TestDequeMatchesSliceModel applies seeded random operations at both ends
// and compares with a plain slice after every step.
func TestDequeMatchesSliceModel(t *testing.T) {
	rng := rand.New(rand.NewSource(3))
	d := NewDeque[int]()
	var model []int
	for step := 0; step < 3000; step++ {
		switch rng.Intn(4) {
		case 0:
			d.PushFront(step)
			model = slices.Insert(model, 0, step)
		case 1:
			d.PushBack(step)
			model = append(model, step)
		case 2:
			v, err := d.PopFront()
			if len(model) == 0 {
				if !errors.Is(err, ErrEmpty) {
					t.Fatalf("PopFront on empty: %v", err)
				}
				continue
			}
			if v != model[0] {
				t.Fatalf("step %d: PopFront = %d, want %d", step, v, model[0])
			}
			model = model[1:]
		default:
			v, err := d.PopBack()
			if len(model) == 0 {
				if !errors.Is(err, ErrEmpty) {
					t.Fatalf("PopBack on empty: %v", err)
				}
				continue
			}
			if v != model[len(model)-1] {
				t.Fatalf("step %d: PopBack = %d, want %d", step, v, model[len(model)-1])
			}
			model = model[:len(model)-1]
		}
		checkDequeInvariants(t, d)
		if !slices.Equal(d.ToSlice(), model) {
			t.Fatalf("step %d: deque %v, model %v", step, d.ToSlice(), model)
		}
	}
}
