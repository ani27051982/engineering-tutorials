// Tests of the map store: placement, the journal, and the switch.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
)

func newStore(t *testing.T) (*MapStore, *vclock.Clock) {
	t.Helper()
	clock := vclock.New()
	s := NewMapStore(clock, randomKeys("map"), time.Second, time.Hour)
	s.AddCell("cell-1", []string{"http://a"}, 100)
	s.AddCell("cell-2", []string{"http://b"}, 100)
	return s, clock
}

func TestPlacement(t *testing.T) {
	s, _ := newStore(t)
	place := func(customer string, size float64, want string) {
		t.Helper()
		e, err := s.Place(customer, size)
		if err != nil || e != (Entry{want, 1}) {
			t.Errorf("%s: %+v %v, want %s", customer, e, err, want)
		}
	}
	place("a", 60, "cell-1") // equal room: by name
	place("b", 50, "cell-2")
	place("c", 40, "cell-2") // 50 free against 40
	place("d", 40, "cell-1")
	place("a", 1, "cell-1") // has a place already
	_, err := s.Place("e", 11)
	wantErr(t, "nowhere is room for 11", err, ErrFull)
	place("e", 10, "cell-2")
	_, err = s.Place("f", 101)
	wantErr(t, "bigger than a cell", err, ErrTooBig)
	s.AddCell("cell-3", []string{"http://c"}, 100)
	place("f", 100, "cell-3")
	v := s.m.Version
	s.AddCell("cell-3", nil, 1) // known already
	if s.m.Version != v || len(s.Cells()) != 3 || s.Cells()[2].Used != 100 || s.Cells()[1].Customers != 3 {
		t.Errorf("%+v", s.Cells())
	}
	for _, bad := range []struct {
		name string
		size float64
	}{{"", 1}, {"Not A Name", 1}, {"g", 0}, {"g", -1}} {
		_, err = s.Place(bad.name, bad.size)
		wantErr(t, "a bad customer", err, ErrBadRequest)
	}
	empty := NewMapStore(vclock.New(), randomKeys("map"), time.Second, time.Hour)
	_, err = empty.Place("a", 1)
	wantErr(t, "no cells at all", err, ErrFull)
}

func TestBeginChecksTheMove(t *testing.T) {
	s, _ := newStore(t)
	for c, size := range map[string]float64{"a": 60} {
		if _, err := s.Place(c, size); err != nil {
			t.Fatal(err)
		}
	}
	_, _ = s.Place("b", 50) // cell-2
	_, err := s.Begin("nobody", "cell-2", "m")
	wantErr(t, "unknown customer", err, ErrNoCustomer)
	_, err = s.Begin("a", "cell-9", "m")
	wantErr(t, "unknown cell", err, ErrBadRequest)
	_, err = s.Begin("a", "cell-1", "m")
	wantErr(t, "the same cell", err, ErrBadRequest)
	_, err = s.Begin("a", "cell-2", "m")
	wantErr(t, "a full cell", err, ErrFull)
	s.AddCell("cell-3", []string{"http://c"}, 100)
	m, err := s.Begin("a", "cell-3", "m")
	if err != nil || m.ID != 1 || m.Term != 1 || m.State != Copying || m.From != "cell-1" || m.Epoch != 1 {
		t.Fatalf("%+v %v", m, err)
	}
	_, err = s.Begin("a", "cell-2", "m")
	wantErr(t, "two moves of one customer", err, ErrState)
	// The customer on its way counts in the target, or two moves could fill
	// the same room.
	if c := s.Cells()[2]; c.Used != 60 || c.Customers != 0 {
		t.Errorf("%+v", c)
	}
	_, err = s.Begin("b", "cell-3", "m")
	wantErr(t, "room that is promised to somebody else", err, ErrFull)
	_, err = s.Move(9)
	wantErr(t, "no such move", err, ErrBadRequest)
}

func TestJournalGoesForwardOnly(t *testing.T) {
	s, clock := newStore(t)
	_, _ = s.Place("a", 1)
	m, _ := s.Begin("a", "cell-2", "m")
	step := func(to MoveState, want error) {
		t.Helper()
		_, err := s.Advance(m.ID, m.Term, to)
		wantErr(t, "to "+string(to), err, want)
	}
	step(Switching, ErrState)
	step(Copying, nil) // the same state again renews the lease
	step(Following, nil)
	step(Copying, nil) // the log was trimmed
	step(Following, nil)
	_, err := s.Switch(m.ID, m.Term, 5)
	wantErr(t, "switch too early", err, ErrState)
	step(Switched, ErrState) // only Switch leads there
	step(Aborting, ErrState) // only Abort leads there
	step(Switching, nil)
	if e, _ := s.Entry("a"); e != (Entry{"cell-1", 1}) {
		t.Errorf("before the switch: %+v", e)
	}
	for i := 0; i < 2; i++ { // the second one asks because the answer was lost
		got, err := s.Switch(m.ID, m.Term, 5)
		if err != nil || got.State != Switched || got.End != 5 {
			t.Fatalf("%+v %v", got, err)
		}
	}
	if e, _ := s.Entry("a"); e != (Entry{"cell-2", 2}) {
		t.Errorf("after the switch: %+v", e)
	}
	_, err = s.Abort(m.ID, m.Term, "")
	wantErr(t, "abort after the switch", err, ErrSwitched)
	step(Cleaning, nil)
	if got, _ := s.Move(m.ID); !got.CleanAt.Equal(clock.Now().Add(time.Hour)) {
		t.Errorf("%v", got.CleanAt)
	}
	if len(s.Moves()) != 1 {
		t.Error("a move that has rows to delete is not over")
	}
	step(Done, nil)
	step(Done, nil)
	step(Copying, ErrState)
	if len(s.Moves()) != 0 {
		t.Error("done is done")
	}
	if _, err := s.Begin("a", "cell-1", "m"); err != nil {
		t.Errorf("and back: %v", err)
	}
}

func TestAbortBeatsALateSwitch(t *testing.T) {
	s, _ := newStore(t)
	_, _ = s.Place("a", 1)
	m, _ := s.Begin("a", "cell-2", "m")
	_, _ = s.Advance(m.ID, 1, Following)
	_, _ = s.Advance(m.ID, 1, Switching)
	for i := 0; i < 2; i++ {
		if got, err := s.Abort(m.ID, 1, "no answer"); err != nil || got.State != Aborting || got.Why != "no answer" {
			t.Fatalf("%+v %v", got, err)
		}
	}
	_, err := s.Switch(m.ID, 1, 5)
	wantErr(t, "a switch that was still on its way", err, ErrState)
	if e, _ := s.Entry("a"); e != (Entry{"cell-1", 1}) {
		t.Errorf("%+v", e)
	}
}

func TestTakeOver(t *testing.T) {
	s, clock := newStore(t)
	_, _ = s.Place("a", 1)
	m, _ := s.Begin("a", "cell-2", "first")
	_, err := s.TakeOver(m.ID, "second")
	wantErr(t, "while the first one works", err, ErrState)
	_, err = s.TakeOver(7, "second")
	wantErr(t, "no such move", err, ErrBadRequest)
	_ = clock.Sleep(ctx, time.Second)
	got, err := s.TakeOver(m.ID, "second")
	if err != nil || got.Term != 2 || got.Mover != "second" {
		t.Fatalf("%+v %v", got, err)
	}
	// The first one wakes up.
	_, err = s.LetGo(m.ID, 1)
	wantErr(t, "let go", err, ErrStaleMover)
	_, err = s.Advance(m.ID, 1, Following)
	wantErr(t, "advance", err, ErrStaleMover)
	_, err = s.Switch(m.ID, 1, 5)
	wantErr(t, "switch", err, ErrStaleMover)
	_, err = s.Abort(m.ID, 1, "")
	wantErr(t, "abort", err, ErrStaleMover)
	_, err = s.Advance(9, 1, Following)
	wantErr(t, "a move that does not exist", err, ErrStaleMover)
	_, _ = s.Abort(m.ID, 2, "")
	_, _ = s.Advance(m.ID, 2, Aborted)
	_ = clock.Sleep(ctx, time.Minute)
	_, err = s.TakeOver(m.ID, "third")
	wantErr(t, "a finished move", err, ErrState)
}

func TestLetGoEndsTheLease(t *testing.T) {
	s, _ := newStore(t)
	_, _ = s.Place("a", 1)
	m, _ := s.Begin("a", "cell-2", "first")
	if _, err := s.LetGo(m.ID, 1); err != nil {
		t.Fatal(err)
	}
	if got, err := s.TakeOver(m.ID, "second"); err != nil || got.Term != 2 {
		t.Errorf("%+v %v", got, err)
	}
}

func TestSealedOnlyIfNewer(t *testing.T) {
	s, _ := newStore(t)
	gen := s.m.Generation
	text := s.Sealed(0, 0)
	m, err := openMap(s.seal, text)
	if err != nil || m.Version != 2 || len(m.Cells) != 2 {
		t.Errorf("%+v %v", m, err)
	}
	if s.Sealed(gen, 2) != nil || &s.Sealed(gen, 1)[0] != &text[0] {
		t.Error("sent again, or signed again, without a change")
	}
	_, _ = s.Place("a", 1)
	if s.Sealed(gen, 2) == nil {
		t.Error("a change was not sent")
	}
	if s.Sealed(gen-1, 99) == nil || s.Sealed(gen+1, 99) == nil {
		t.Error("a router with the map of another store was told that there is nothing newer")
	}
}
