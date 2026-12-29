// Tests of a cell's database: ownership, idempotency, the commit log and the
// steps of a move.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"errors"
	"fmt"
	"reflect"
	"testing"
)

func open(t *testing.T, customer string, orders int) *DB {
	t.Helper()
	db := NewDB()
	if err := db.OpenNew(customer); err != nil {
		t.Fatal(err)
	}
	for i := 1; i <= orders; i++ {
		if _, created, err := db.Create(Call{customer, 1}, fmt.Sprint("k", i), "x", int64(i)); err != nil || !created {
			t.Fatal(created, err)
		}
	}
	return db
}

func TestOnlyTheOwnerAtTheRightEpochIsServed(t *testing.T) {
	db := open(t, "acme", 1)
	try := func(c Call) error {
		_, _, err := db.Create(c, "new", "x", 1)
		_, err2 := db.List(c, 0, 10)
		_, err3 := db.Total(c)
		if ReasonOf(err) != ReasonOf(err2) || ReasonOf(err) != ReasonOf(err3) {
			t.Errorf("%v: write and reads differ: %v, %v, %v", c, err, err2, err3)
		}
		return err
	}
	wantErr(t, "a customer that was never here", try(Call{"globex", 1}), ErrPaused)
	wantErr(t, "a map that is ahead", try(Call{"acme", 2}), ErrPaused)
	if _, err := db.Fence(tok(1, 1, 1), "acme", 1); err != nil {
		t.Fatal(err)
	}
	wantErr(t, "fenced", try(Call{"acme", 1}), ErrPaused)
	if err := db.Leave(tok(1, 1, 2), "acme", 2, "cell-2"); err != nil {
		t.Fatal(err)
	}
	err := try(Call{"acme", 1})
	var moved *movedError
	if !errors.As(err, &moved) || *moved != (movedError{"cell-2", 2}) || err.Error() != ErrMoved.Text {
		t.Errorf("moved: %v", err)
	}
	// Back again, at epoch 3: a call at epoch 1 reaches the right cell by
	// accident and is still refused.
	for _, e := range []error{db.Stage(tok(2, 1, 1), "acme", 7), db.Activate(tok(2, 1, 2), "acme", 3, 7)} {
		if e != nil {
			t.Fatal(e)
		}
	}
	if err := try(Call{"acme", 1}); !errors.As(err, &moved) || *moved != (movedError{"", 3}) {
		t.Errorf("came back: %v", err)
	}
}

func TestKeysMakeOrdersSafeToRepeat(t *testing.T) {
	db := open(t, "acme", 2)
	o, created, err := db.Create(Call{"acme", 1}, "k1", "x", 1)
	if err != nil || created || o.ID != "acme-1" {
		t.Errorf("%+v %v %v", o, created, err)
	}
	for _, x := range []struct {
		item  string
		cents int64
	}{{"y", 1}, {"x", 9}} {
		if _, _, err := db.Create(Call{"acme", 1}, "k1", x.item, x.cents); err != ErrKeyReused {
			t.Errorf("%v: %v", x, err)
		}
	}
	d, _ := db.Total(Call{"acme", 1})
	if d.Orders != 2 || d.Cents != 3 || d.Queued != 2 {
		t.Errorf("%+v", d)
	}
}

func TestListPages(t *testing.T) {
	db := open(t, "acme", 5)
	for _, x := range []struct {
		after int64
		limit int
		want  string
	}{{0, 2, "[1 2]"}, {3, 10, "[4 5]"}, {5, 10, "[]"}, {99, 1, "[]"}, {-7, 1, "[1]"}} {
		rows, err := db.List(Call{"acme", 1}, x.after, x.limit)
		got := []int64{}
		for _, r := range rows {
			got = append(got, r.Seq)
		}
		if err != nil || fmt.Sprint(got) != x.want {
			t.Errorf("%+v: %v %v", x, got, err)
		}
	}
}

func TestWorkerConfirmsEachOrderOnceAndOnlyItsOwn(t *testing.T) {
	db := open(t, "acme", 5)
	if err := db.OpenNew("globex"); err != nil {
		t.Fatal(err)
	}
	if _, _, err := db.Create(Call{"globex", 1}, "k", "x", 1); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Fence(tok(1, 1, 1), "globex", 1); err != nil {
		t.Fatal(err)
	}
	if n := db.Confirm(2); n != 2 {
		t.Errorf("first round: %d", n)
	}
	if n := db.Confirm(10); n != 3 {
		t.Errorf("second round: %d", n)
	}
	if n := db.Confirm(10); n != 0 {
		t.Errorf("nothing left: %d", n)
	}
	rows, _ := db.List(Call{"acme", 1}, 0, 10)
	for _, o := range rows {
		if o.Confirmations != 1 || o.Queued {
			t.Errorf("%+v", o)
		}
	}
	if _, d := db.Status("globex"); d.Queued != 1 {
		t.Error("the worker touched a fenced customer")
	}
}

// Whatever was cut from the log, the tables come out the same after a crash.
func TestRecoverBuildsTheSameTables(t *testing.T) {
	for _, keep := range []int{1000, 20, 3, 0} {
		db := open(t, "acme", 30)
		db.Confirm(7)
		db.Trim(keep)
		if _, _, err := db.Create(Call{"acme", 1}, "late", "x", 5); err != nil {
			t.Fatal(err)
		}
		if err := db.Stage(tok(1, 1, 1), "globex", 5); err != nil {
			t.Fatal(err)
		}
		if err := db.Import(tok(1, 1, 2), "globex", 5, 5, []Order{{Seq: 1, ID: "globex-1", Key: "a", Queued: true}}); err != nil {
			t.Fatal(err)
		}
		db.mu.Lock()
		before := map[string]tenant{}
		for c, x := range db.live {
			before[c] = *x.clone()
		}
		db.mu.Unlock()
		db.Recover()
		for c, x := range db.live {
			if got, want := *x.clone(), before[c]; !reflect.DeepEqual(got, want) {
				t.Errorf("keep %d, %s:\n%+v\n%+v", keep, c, got, want)
			}
		}
		if len(db.live) != 2 {
			t.Errorf("keep %d: %d customers", keep, len(db.live))
		}
	}
}

func TestChangesOfTheLog(t *testing.T) {
	db := open(t, "acme", 3) // records: owner, 3 orders
	if err := db.OpenNew("globex"); err != nil {
		t.Fatal(err)
	}
	db.Confirm(1) // record 6
	seqs := func(rows []Order) (out []int64) {
		for _, r := range rows {
			out = append(out, r.Seq)
		}
		return out
	}
	rows, to, more, err := db.Changes("acme", 0, 100)
	if err != nil || fmt.Sprint(seqs(rows)) != "[1 2 3 1]" || to != 6 || more != 0 {
		t.Errorf("all: %v %d %d %v", seqs(rows), to, more, err)
	}
	// A page ends right before the first row that did not fit.
	rows, to, more, _ = db.Changes("acme", 0, 2)
	if fmt.Sprint(seqs(rows)) != "[1 2]" || to != 3 || more != 2 {
		t.Errorf("page: %v %d %d", seqs(rows), to, more)
	}
	rows, to, more, _ = db.Changes("acme", to, 2)
	if fmt.Sprint(seqs(rows)) != "[3 1]" || to != 6 || more != 0 {
		t.Errorf("next page: %v %d %d", seqs(rows), to, more)
	}
	if rows, to, _, _ = db.Changes("acme", 99, 2); len(rows) != 0 || to != 6 {
		t.Errorf("beyond the end: %v %d", rows, to)
	}
	db.Trim(2)
	if _, _, _, err = db.Changes("acme", 3, 2); err != ErrLogGone {
		t.Errorf("trimmed: %v", err)
	}
	if _, _, _, err = db.Changes("acme", 4, 2); err != nil {
		t.Errorf("just not trimmed: %v", err)
	}
}

// Every command in every state: what is refused changes nothing.
func TestCommandsRefuseTheWrongState(t *testing.T) {
	setup := map[State]func(db *DB){
		None:    func(*DB) {},
		Staging: func(db *DB) { _ = db.Stage(tok(1, 1, 1), "acme", 7) },
		Active:  func(db *DB) { _ = db.OpenNew("acme") },
		Fenced:  func(db *DB) { _ = db.OpenNew("acme"); _, _ = db.Fence(tok(1, 1, 1), "acme", 1) },
		Moved: func(db *DB) {
			_ = db.OpenNew("acme")
			_, _ = db.Fence(tok(1, 1, 1), "acme", 1)
			_ = db.Leave(tok(1, 1, 2), "acme", 2, "cell-2")
		},
	}
	next := tok(1, 1, 9)
	commands := map[string]struct {
		run func(db *DB) error
		ok  map[State]State // allowed from, and what follows
	}{
		"open":     {func(db *DB) error { return db.OpenNew("acme") }, map[State]State{None: Active, Active: Active, Fenced: Fenced}},
		"stage":    {func(db *DB) error { return db.Stage(next, "acme", 3) }, map[State]State{None: Staging, Staging: Staging, Moved: Staging}},
		"import":   {func(db *DB) error { return db.Import(next, "acme", 7, 9, nil) }, map[State]State{Staging: Staging}},
		"fence":    {func(db *DB) error { _, err := db.Fence(next, "acme", 1); return err }, map[State]State{Active: Fenced, Fenced: Fenced}},
		"unfence":  {func(db *DB) error { return db.Unfence(next, "acme", 1) }, map[State]State{Active: Active, Fenced: Active}},
		"activate": {func(db *DB) error { return db.Activate(next, "acme", 2, 7) }, map[State]State{Staging: Active}},
		"leave":    {func(db *DB) error { return db.Leave(next, "acme", 2, "cell-2") }, map[State]State{Fenced: Moved, Moved: Moved}},
		"drop":     {func(db *DB) error { return db.Drop(next, "acme") }, map[State]State{None: None, Staging: None, Moved: Moved}},
		"snapshot": {func(db *DB) error { _, _, err := db.Snapshot("acme", 0, 1); return err }, map[State]State{Active: Active, Fenced: Fenced}},
	}
	for name, c := range commands {
		for state, prepare := range setup {
			db := NewDB()
			prepare(db)
			before, _ := db.Status("acme")
			if before.State != state {
				t.Fatalf("setup of %q gave %q", state, before.State)
			}
			err := c.run(db)
			after, _ := db.Status("acme")
			want, allowed := c.ok[state]
			if !allowed {
				want = state
				wantErr(t, name+" while "+string(state), err, ErrState)
				if after != before {
					t.Errorf("%s while %q was refused and changed %+v to %+v", name, state, before, after)
				}
			}
			if (allowed && err != nil) || after.State != want {
				t.Errorf("%s while %q: %q, %v; want %q", name, state, after.State, err, want)
			}
		}
	}
	// The right state at the wrong epoch or position.
	db := open(t, "acme", 0)
	_, err := db.Fence(next, "acme", 5)
	wantErr(t, "fence at another epoch", err, ErrState)
	wantErr(t, "unfence at another epoch", db.Unfence(next, "acme", 5), ErrState)
	_ = db.Stage(next, "globex", 7)
	wantErr(t, "a gap in the log", db.Import(tok(2, 1, 1), "globex", 8, 9, nil), ErrState)
	wantErr(t, "a gap in the rows", db.Import(tok(2, 1, 1), "globex", 7, 7, []Order{{Seq: 1}, {Seq: 3}}), ErrState)
	wantErr(t, "row 0", db.Import(tok(2, 1, 1), "globex", 7, 7, []Order{{Seq: 0}}), ErrState)
	if _, d := db.Status("globex"); d.Orders != 0 {
		t.Error("half of a refused page was stored")
	}
	wantErr(t, "a copy that does not reach the end", db.Activate(tok(2, 1, 1), "globex", 2, 9), ErrState)
	wantErr(t, "open a customer that is being copied here", db.OpenNew("globex"), ErrState)
}

func TestTokensGrow(t *testing.T) {
	order := []Token{{}, tok(1, 1, 1), tok(1, 1, 2), tok(1, 2, 1), tok(2, 1, 1), tok(2, 1, 5), tok(3, 0, 0)}
	for i, a := range order {
		for k, b := range order {
			if a.after(b) != (i > k) {
				t.Errorf("%v after %v: %v", a, b, a.after(b))
			}
		}
	}
	db := open(t, "acme", 1)
	if err := db.Unfence(tok(5, 2, 1), "acme", 1); err != nil { // nothing to do, and still worth it
		t.Fatal(err)
	}
	for _, old := range []Token{{}, tok(4, 9, 9), tok(5, 1, 9), tok(5, 2, 1)} {
		if _, err := db.Fence(old, "acme", 1); err != ErrStaleMover {
			t.Errorf("%v: %v", old, err)
		}
	}
	if o, _ := db.Status("acme"); o.State != Active {
		t.Error("an old command got through")
	}
}

func TestImportTwiceIsImportOnce(t *testing.T) {
	db := NewDB()
	rows := []Order{{Seq: 1, ID: "a-1", Key: "k1", Cents: 5, Queued: true}, {Seq: 2, ID: "a-2", Key: "k2", Cents: 7, Queued: true}}
	step := uint64(0)
	next := func() Token { step++; return tok(1, 1, step) }
	for _, err := range []error{db.Stage(next(), "a", 3), db.Import(next(), "a", 3, 9, rows), db.Import(next(), "a", 3, 9, rows)} {
		if err != nil {
			t.Fatal(err)
		}
	}
	if o, d := db.Status("a"); d.Orders != 2 || d.Cents != 12 || d.Queued != 2 || o.Applied != 9 {
		t.Errorf("%+v %+v", o, d)
	}
	for i := 0; i < 2; i++ { // the answer to the first one got lost
		if err := db.Activate(next(), "a", 2, 9); err != nil {
			t.Fatal(err)
		}
	}
	if o, _ := db.Status("a"); o.State != Active || o.Epoch != 2 {
		t.Errorf("%+v", o)
	}
}

// The worker trims with the lock held, after every few orders. If each time
// the whole rest of the log were copied, all customers would wait for it.
func TestTrimDoesNotCopyTheLog(t *testing.T) {
	db := open(t, "acme", 50)
	first := &db.log[11]
	db.Trim(40)
	if len(db.log) != 40 || &db.log[0] != first {
		t.Errorf("%d records, copied to another place: %v", len(db.log), &db.log[0] != first)
	}
	if _, _, _, err := db.Changes("acme", db.trimmed, 100); err != nil {
		t.Error(err)
	}
}

// The customer has moved away, and a move back is prepared here. Until the
// switch the forwarding address is as good as before, also if the move is
// called off.
func TestAddressStaysWhileACopyIsMade(t *testing.T) {
	db := open(t, "acme", 1)
	steps := []error{}
	_, err := db.Fence(tok(1, 1, 1), "acme", 1)
	steps = append(steps, err, db.Leave(tok(1, 1, 2), "acme", 2, "cell-2"))
	old := func(when string) {
		t.Helper()
		_, err := db.Total(Call{"acme", 1})
		var moved *movedError
		if !errors.As(err, &moved) || *moved != (movedError{"cell-2", 2}) {
			t.Errorf("%s: %v", when, err)
		}
	}
	old("moved")
	steps = append(steps, db.Stage(tok(2, 1, 1), "acme", 9), db.Stage(tok(2, 1, 2), "acme", 9)) // the first answer got lost
	old("staged")
	steps = append(steps, db.Import(tok(2, 1, 3), "acme", 9, 9, []Order{{Seq: 1, ID: "acme-1"}}))
	old("filled")
	if _, err := db.Total(Call{"acme", 3}); !errors.Is(err, ErrPaused) {
		t.Errorf("switched and not open yet: %v", err)
	}
	steps = append(steps, db.Drop(tok(2, 1, 4), "acme"))
	old("called off")
	if o, d := db.Status("acme"); o != (Owner{State: Moved, Epoch: 2, To: "cell-2", Token: tok(2, 1, 4)}) || d.Orders != 0 {
		t.Errorf("%+v %+v", o, d)
	}
	steps = append(steps, db.Stage(tok(3, 1, 1), "acme", 9), db.Activate(tok(3, 1, 2), "acme", 3, 9))
	if o, _ := db.Status("acme"); o != (Owner{State: Active, Epoch: 3, Token: tok(3, 1, 2)}) {
		t.Errorf("back again: %+v", o)
	}
	for i, err := range steps {
		if err != nil {
			t.Errorf("step %d: %v", i, err)
		}
	}
}

func TestDigestTellsCopiesApart(t *testing.T) {
	a, b := open(t, "acme", 3), open(t, "acme", 3)
	digest := func(db *DB) Digest { _, d := db.Status("acme"); return d }
	if digest(a) != digest(b) {
		t.Error("equal rows, different digests")
	}
	a.Confirm(1)
	if digest(a) == digest(b) {
		t.Error("a confirmation is missing and the digest does not show it")
	}
}

func TestSizesAndWatch(t *testing.T) {
	db := open(t, "acme", 1)
	var seen []uint64
	db.Watch(func(r Record) { seen = append(seen, r.LSN) })
	_ = db.Stage(tok(1, 1, 1), "globex", 0)
	_ = db.Drop(tok(1, 1, 2), "globex")
	n, head := db.Sizes()
	if len(n) != 1 || n[Active] != 1 || head != 6 || fmt.Sprint(seen) != "[3 4 5 6]" {
		t.Errorf("%v %d %v", n, head, seen)
	}
}
