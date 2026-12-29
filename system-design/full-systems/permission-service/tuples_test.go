// Tests for the multi-version tuple store.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"fmt"
	"math/rand/v2"
	"testing"
)

func read(t *testing.T, b Backend, v Version, q Query) Result {
	t.Helper()
	res, err := b.Read(ctx0, v, []Query{q})
	if err != nil {
		t.Fatal(err)
	}
	return res[0]
}

func direct(t *testing.T, s string) Query {
	q := question(s)
	return Query{Set: q.Set, Kind: KindDirect, User: q.User}
}

func TestEveryVersionStaysReadable(t *testing.T) {
	s := NewTuples()
	const bob = "doc:x#viewer@user:bob"
	s.Apply(1, adds(bob, "doc:x#viewer@group:b#member", "doc:x#viewer@group:a#member"))
	s.Apply(2, removes(bob, "doc:x#viewer@user:nobody"))
	s.Apply(3, adds(bob, "doc:x#viewer@group:a#member"))
	s.Apply(4, removes(bob, "doc:x#viewer@group:a#member"))
	for v, want := range map[Version]bool{0: false, 1: true, 2: false, 3: true, 4: false} {
		if got := read(t, s, v, direct(t, bob)).Found; got != want {
			t.Errorf("version %d: %v", v, got)
		}
	}
	all := Query{Set: set(t, "doc:x#viewer"), Kind: KindAll}
	if r := read(t, s, 3, all); len(r.Subjects) != 3 || r.Subjects[0].ID != "a" || !r.Users[obj(t, "user:bob")] {
		t.Errorf("version 3: %v", r)
	}
	if r := read(t, s, 4, Query{Set: set(t, "doc:x#viewer"), Kind: KindUsersets}); len(r.Subjects) != 1 {
		t.Errorf("version 4: %v", r)
	}
	if r := read(t, s, 4, Query{Set: set(t, "doc:other#viewer"), Kind: KindAll}); len(r.Subjects) != 0 {
		t.Errorf("an unknown set has subjects: %v", r)
	}
	if s.Has(MustTuple(bob)) || s.Has(MustTuple("doc:none#viewer@user:x")) || !s.Has(MustTuple("doc:x#viewer@group:b#member")) {
		t.Error("Has looks at the newest version")
	}
	_, err := s.Read(ctx0, 5, nil)
	wantErr(t, err, ErrFutureToken)
}

func TestCleanForgetsOnlyWhatNobodyMaySee(t *testing.T) {
	s := NewTuples()
	const bob, ann = "doc:x#viewer@user:bob", "doc:y#viewer@user:ann"
	s.Apply(1, adds(bob, ann, "doc:x#viewer@group:g#member"))
	s.Apply(2, removes(bob))
	s.Apply(3, adds(bob))
	s.Apply(4, removes(ann))
	if s.Ranges() != 4 {
		t.Fatalf("%d ranges", s.Ranges())
	}
	s.Clean(3)
	s.Clean(2) // going back changes nothing
	if _, err := s.Read(ctx0, 2, nil); err != ErrVersionGone {
		t.Errorf("version 2: %v", err)
	}
	if s.Horizon() != 3 || !read(t, s, 3, direct(t, bob)).Found || !read(t, s, 3, direct(t, ann)).Found {
		t.Error("version 3 has changed")
	}
	s.Clean(99) // at most the newest version
	if s.Horizon() != 4 || s.Ranges() != 2 || read(t, s, 4, direct(t, ann)).Found {
		t.Errorf("horizon %d, %d ranges", s.Horizon(), s.Ranges())
	}
}

func TestDumpAndRestore(t *testing.T) {
	a, b := NewTuples(), NewTuples()
	a.Apply(1, adds("doc:x#viewer@user:bob", "doc:x#viewer@group:g#member", "doc:x#owner@user:ann"))
	a.Apply(2, removes("doc:x#owner@user:ann", "doc:x#viewer@group:g#member"))
	b.Apply(1, adds("doc:old#viewer@user:x"))
	b.Restore(a.Dump())
	if b.Head() != 2 || b.Ranges() != 1 || !b.Has(MustTuple("doc:x#viewer@user:bob")) || b.Has(MustTuple("doc:old#viewer@user:x")) {
		t.Errorf("head %d, %d ranges", b.Head(), b.Ranges())
	}
	if _, err := b.Read(ctx0, 1, nil); err != ErrVersionGone {
		t.Errorf("a version from before the dump: %v", err)
	}
}

// Clean works through notes about what has ended. After thousands of random
// commits and cleanings, every version that is left reads as in a store that
// was never cleaned, and nothing is kept that no such version can see.
func TestCleanForgetsAllOfWhatNobodyMaySee(t *testing.T) {
	r := rand.New(rand.NewPCG(3, 9))
	kept, cleaned := NewTuples(), NewTuples()
	for v := Version(1); v <= 3000; v++ {
		var changes []Change
		seen := map[Tuple]bool{}
		for i := r.IntN(4); i >= 0; i-- {
			sub := fmt.Sprintf("user:%d", r.IntN(4))
			if r.IntN(3) == 0 {
				sub = fmt.Sprintf("group:%d#member", r.IntN(3))
			}
			x := MustTuple(fmt.Sprintf("doc:%d#viewer@%s", r.IntN(6), sub))
			if !seen[x] {
				seen[x] = true
				changes = append(changes, Change{Add: r.IntN(2) == 0, Tuple: x})
			}
		}
		kept.Apply(v, changes)
		cleaned.Apply(v, changes)
		if r.IntN(4) == 0 {
			cleaned.Clean(v - Version(r.IntN(30)))
		}
		at := cleaned.Horizon() + Version(r.IntN(int(v-cleaned.Horizon())+1))
		for d := 0; d < 6; d++ {
			q := Query{Set: set(t, fmt.Sprintf("doc:%d#viewer", d)), Kind: KindAll}
			if a, b := read(t, cleaned, at, q), read(t, kept, at, q); fmt.Sprint(a.Subjects) != fmt.Sprint(b.Subjects) {
				t.Fatalf("version %d of %d, doc:%d: %v, without cleaning %v", at, v, d, a.Subjects, b.Subjects)
			}
		}
	}
	cleaned.Clean(3000)
	_, now := cleaned.Dump()
	if cleaned.Ranges() != len(now) || len(cleaned.over) != 0 {
		t.Errorf("%d ranges for %d tuples, %d notes left", cleaned.Ranges(), len(now), len(cleaned.over))
	}
}
