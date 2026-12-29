// Tests for the main store: commits, preconditions, the log, cleaning, faults.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"errors"
	"fmt"
	"testing"
	"time"
)

func newMain(retention time.Duration) (*Main, *ManualClock) {
	clock := NewManualClock(Epoch)
	return NewMain(MustSchema(DefaultSchema), clock, retention), clock
}

func TestEveryRealChangeIsOneVersion(t *testing.T) {
	m, clock := newMain(time.Hour)
	a := mustWrite(t, m, adds("doc:x#viewer@user:bob", "doc:x#viewer@user:ann"))
	clock.Advance(time.Second)
	same := mustWrite(t, m, append(adds("doc:x#viewer@user:bob"), removes("doc:x#viewer@user:zoe")...))
	b := mustWrite(t, m, append(adds("doc:x#viewer@user:ann"), removes("doc:x#viewer@user:bob")...))
	if a.Version != 1 || same.Version != 1 || b.Version != 2 {
		t.Errorf("versions %d %d %d", a.Version, same.Version, b.Version)
	}
	if !same.AsOf.Equal(Epoch.Add(time.Second)) {
		t.Errorf("version 1 is still the newest at %v", same.AsOf)
	}
	tail, err := m.Follow(1, 0)
	if err != nil || len(tail.Records) != 1 || len(tail.Records[0].Changes) != 1 {
		t.Errorf("the log holds real changes only: %+v %v", tail, err)
	}
}

func TestWriteRefusesNonsense(t *testing.T) {
	m, _ := newMain(time.Hour)
	_, err := m.Write(ctx0, adds("doc:x#owner@group:g#member"), nil)
	wantErr(t, err, ErrBadRequest)
	_, err = m.Write(ctx0, append(adds("doc:x#owner@user:a"), removes("doc:x#owner@user:a")...), nil)
	wantErr(t, err, ErrBadRequest)
	if m.tuples.Head() != 0 {
		t.Error("something was written")
	}
}

func TestPreconditions(t *testing.T) {
	m, _ := newMain(time.Hour)
	ann, bob, x := MustTuple("doc:x#owner@user:ann"), MustTuple("doc:x#viewer@user:bob"), obj(t, "doc:x")
	first := mustWrite(t, m, []Change{{true, ann}})
	try := func(p Precondition) error {
		_, err := m.Write(ctx0, adds("doc:x#viewer@user:new"), []Precondition{p})
		return err
	}
	wantErr(t, try(Precondition{Exists: &bob}), ErrConflict)
	wantErr(t, try(Precondition{Absent: &ann}), ErrConflict)
	mustWrite(t, m, adds("doc:y#viewer@user:bob")) // another object does not matter
	mustWrite(t, m, []Change{{true, bob}})
	wantErr(t, try(Precondition{Unchanged: &x, Since: first}), ErrConflict)
	nobody := MustTuple("doc:x#editor@user:q")
	for _, p := range []Precondition{{Exists: &ann}, {Absent: &nobody}, {Unchanged: &x}} {
		p.Since, _ = m.Head(ctx0)
		if err := try(p); err != nil {
			t.Errorf("%+v: %v", p, err)
		}
		mustWrite(t, m, removes("doc:x#viewer@user:new"))
	}
}

func TestFollowWaitsForTheLag(t *testing.T) {
	m, clock := newMain(time.Hour)
	mustWrite(t, m, adds("doc:x#viewer@user:a"))
	clock.Advance(time.Second)
	mustWrite(t, m, adds("doc:x#viewer@user:b"))
	tail, _ := m.Follow(0, time.Second)
	if len(tail.Records) != 1 || !tail.AsOf.Equal(Epoch) {
		t.Errorf("%d records as of %v", len(tail.Records), tail.AsOf)
	}
	_, err := m.Follow(7, 0)
	wantErr(t, err, ErrFutureToken)
}

func TestCleanKeepsWhatIsYoungerThanTheRetention(t *testing.T) {
	m, clock := newMain(10 * time.Second)
	for i := 0; i < 3; i++ {
		mustWrite(t, m, adds("doc:x#viewer@user:"+string(rune('a'+i))))
		clock.Advance(6 * time.Second)
	}
	m.Clean() // now 18 s: the commits at 0 s and 6 s are over, but version 2 was the newest one 10 s ago
	if m.LogLen() != 1 || m.tuples.Horizon() != 2 {
		t.Errorf("%d records, horizon %d", m.LogLen(), m.tuples.Horizon())
	}
	_, err := m.Follow(1, 0)
	wantErr(t, err, ErrLogGone)
	if _, err := m.Follow(2, 0); err != nil {
		t.Error(err)
	}
}

// Losing the log must not shorten what can be read: it did, and checks that
// were under way got "version gone".
func TestTrimmingTheLogKeepsOldVersions(t *testing.T) {
	m, _ := newMain(time.Hour)
	mustWrite(t, m, adds("doc:x#viewer@user:a"))
	mustWrite(t, m, adds("doc:x#viewer@user:b"))
	m.TrimLog(99)
	m.Clean()
	if m.LogLen() != 0 || m.tuples.Horizon() != 0 {
		t.Errorf("%d records, horizon %d", m.LogLen(), m.tuples.Horizon())
	}
}

func TestStoreFaults(t *testing.T) {
	m, clock := newMain(time.Hour)
	mustWrite(t, m, adds("doc:x#viewer@user:a"))
	m.SetDelay(func() time.Duration { return 7 * time.Millisecond })
	if _, err := m.Read(ctx0, 1, nil); err != nil || clock.Now() != Epoch.Add(7*time.Millisecond) {
		t.Errorf("a read took until %v, %v", clock.Now(), err)
	}
	m.SetFault(FaultDown)
	_, err := m.Read(ctx0, 1, nil)
	wantErr(t, err, ErrStoreDown)
	_, err = m.Write(ctx0, adds("doc:x#viewer@user:b"), nil)
	wantErr(t, err, ErrStoreDown)
	_, err = m.Follow(0, 0)
	wantErr(t, err, ErrStoreDown)
	m.SetFault(FaultHang)
	short, cancel := clock.WithTimeout(ctx0, time.Second)
	defer cancel()
	if _, err = m.Head(short); !errors.Is(Classify(err), ErrDeadline) {
		t.Errorf("a store that hangs: %v", err)
	}
	_, err = m.Head(ctx0) // without a deadline it gives up after an hour, and never says yes
	wantErr(t, err, ErrStoreDown)
	if m.Calls() != 6 {
		t.Errorf("%d calls", m.Calls())
	}
}

// Bug: the store remembered every object that ever had a tuple, for ever.
func TestObjectsWithoutTuplesAreForgotten(t *testing.T) {
	m, clock := newMain(10 * time.Second)
	old := mustWrite(t, m, adds("doc:stays#owner@user:ann", "doc:back#owner@user:ann"))
	mustWrite(t, m, removes("doc:back#owner@user:ann"))
	for i := 0; i < 1000; i++ {
		s := fmt.Sprintf("doc:%d#viewer@user:bob", i)
		mustWrite(t, m, adds(s))
		mustWrite(t, m, removes(s))
	}
	clock.Advance(9 * time.Second)
	mustWrite(t, m, adds("doc:back#owner@user:ann"))
	since := func(object string) error {
		o := obj(t, object)
		return m.holds(Precondition{Unchanged: &o, Since: old})
	}
	wantErr(t, since("doc:7"), ErrConflict)
	clock.Advance(9 * time.Second)
	m.Clean()
	if len(m.changed) != 2 || len(m.emptied) != 0 {
		t.Errorf("%d objects remembered, two have tuples", len(m.changed))
	}
	// What is forgotten counts as changed: a wrong "unchanged" could overwrite
	// somebody's removal, a wrong "changed" only costs one more look.
	wantErr(t, since("doc:7"), ErrConflict)
	wantErr(t, since("doc:back"), ErrConflict)
	if err := since("doc:stays"); err != nil {
		t.Errorf("it has not changed: %v", err)
	}
}
