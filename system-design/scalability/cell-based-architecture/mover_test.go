// Tests of the mover: a move under writes, lost answers, late commands,
// movers that die, sleep or lose the map store, and coming back.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/vnet"
)

var fast = MoverConfig{Timeout: 100 * time.Millisecond}

// ready is a lab with acme in cell-1 and n orders.
func ready(t *testing.T, n int) *lab {
	l := newLab(t, Config{Lease: time.Second, Safety: time.Minute, Mover: fast, Work: time.Hour})
	l.add("acme")
	db := l.Cell("cell-1").DB
	for i := 1; i <= n; i++ {
		if _, _, err := db.Create(Call{"acme", 1}, fmt.Sprint("k", i), "x", 1); err != nil {
			t.Fatal(err)
		}
	}
	return l
}

// at checks where acme is, that nobody else serves it, and its orders.
func (l *lab) at(cell string, epoch uint64, orders int) {
	l.t.Helper()
	if e, _ := l.Store.Entry("acme"); e != (Entry{cell, epoch}) {
		l.t.Errorf("the map says %+v, want %s at epoch %d", e, cell, epoch)
	}
	for _, name := range l.CellNames() {
		if active := l.state(name, "acme") == Active; active != (name == cell) {
			l.t.Errorf("%s is %q", name, l.state(name, "acme"))
		}
	}
	if d, err := l.Cell(cell).DB.Total(Call{"acme", epoch}); err != nil || d.Orders != orders {
		l.t.Errorf("%d orders, want %d (%v)", d.Orders, orders, err)
	}
}

func TestMoveAndClean(t *testing.T) {
	l := ready(t, 1234)
	m, err := l.Mover.Move(ctx, "acme", "cell-2")
	if err != nil || m.State != Cleaning {
		t.Fatalf("%+v %v", m, err)
	}
	l.at("cell-2", 2, 1234)
	if o, d := l.Cell("cell-1").DB.Status("acme"); o.State != Moved || o.To != "cell-2" || o.Epoch != 2 || d.Orders != 1234 {
		t.Errorf("the source keeps the rows for a while and forwards: %+v %+v", o, d)
	}
	if n, err := l.Mover.Sweep(ctx); n != 0 || err != nil {
		t.Errorf("too early: %d %v", n, err)
	}
	_ = l.clock.Sleep(ctx, time.Minute)
	if n, err := l.Mover.Sweep(ctx); n != 1 || err != nil {
		t.Errorf("%d %v", n, err)
	}
	if o, d := l.Cell("cell-1").DB.Status("acme"); o.State != Moved || d.Orders != 0 {
		t.Errorf("the rows are gone, the address stays: %+v %+v", o, d)
	}
	if len(l.Store.Moves()) != 0 {
		t.Error("not over")
	}
	// A router that has slept through all of it still finds the customer.
	l.r.Maps.m.Customers["acme"] = Entry{"cell-1", 1}
	delete(l.r.Maps.hints, "acme")
	if status, text := l.call("acme", "POST", "/v1/orders", "k7", `{"item":"x","cents":1}`); status != 200 || !strings.Contains(text, `"acme-7"`) {
		t.Errorf("the key did not move along: %d %s", status, text)
	}
	if l.r.Redirects() != 1 {
		t.Errorf("%d redirects", l.r.Redirects())
	}
}

func TestMoveWithoutPause(t *testing.T) { // no safety period: everything in one go
	l := ready(t, 3)
	l.Store.safety = 0
	if m, err := l.Mover.Move(ctx, "acme", "cell-2"); err != nil || m.State != Done {
		t.Errorf("%+v %v", m, err)
	}
}

func TestMoveErrors(t *testing.T) {
	l := ready(t, 1)
	_, err := l.Mover.Move(ctx, "nobody", "cell-2")
	wantErr(t, "unknown customer", err, ErrNoCustomer)
	l.StopStore()
	_, err = l.Mover.Move(ctx, "acme", "cell-2")
	wantErr(t, "no map store", err, ErrUnreachable)
	_, err = l.Mover.Sweep(ctx)
	wantErr(t, "no map store for the sweep", err, ErrUnreachable)
}

// Every single call of a move is lost once, and then every single answer.
// The move goes through all the same, with every row.
func TestEveryCallMayBeLostOnce(t *testing.T) {
	for _, op := range []string{"cells", "snapshot", "stage", "import", "advance", "status", "changes", "fence", "switch", "activate", "leave"} {
		for name, f := range map[string]vnet.Fault{"request": {LoseRequest: true}, "answer": {LoseAnswer: true}, "late": {Late: 150 * time.Millisecond}} {
			for n := 1; n <= 3; n++ {
				l := ready(t, 700)
				l.fault(op, n, f)
				_, err := l.Mover.Move(ctx, "acme", "cell-2")
				l.net.Judge = nil
				if op == "cells" && n == 1 {
					wantErr(t, op, err, ErrDeadline) // nothing has begun
					_ = l.clock.Sleep(ctx, 2*time.Second)
					_, err = l.Mover.Sweep(ctx)
				}
				if err != nil {
					t.Errorf("%s %d lost %s: %v", op, n, name, err)
				}
				l.at("cell-2", 2, 700)
			}
		}
	}
}

// A cell that never answers one kind of call: before the switch the move is
// called off, after it the customer is in the new cell as soon as that one
// answers.
func TestCellThatDoesNotAnswer(t *testing.T) {
	for _, op := range []string{"snapshot", "stage", "import", "changes", "status", "fence"} {
		l := ready(t, 10)
		l.lose(op)
		_, err := l.Mover.Move(ctx, "acme", "cell-2")
		wantErr(t, op, err, ErrCalledOff)
		l.net.Judge = nil
		l.at("cell-1", 1, 10)
		if m, _ := l.Store.Move(1); m.State != Aborted || !strings.Contains(m.Why, op) {
			t.Errorf("%s: %+v", op, m)
		}
	}
	for _, op := range []string{"activate", "leave"} {
		l := ready(t, 10)
		l.lose(op)
		_, err := l.Mover.Move(ctx, "acme", "cell-2")
		wantErr(t, op, err, ErrDeadline)
		l.net.Judge = nil
		_ = l.clock.Sleep(ctx, time.Second)
		if _, err := l.Mover.Sweep(ctx); err != nil {
			t.Error(err)
		}
		l.at("cell-2", 2, 10)
	}
	for _, op := range []string{"unfence", "drop"} { // and the way back is interrupted
		l := ready(t, 10)
		l.lose("status", op)
		_, err := l.Mover.Move(ctx, "acme", "cell-2")
		wantErr(t, op, err, ErrDeadline)
		l.net.Judge = nil
		_ = l.clock.Sleep(ctx, time.Second)
		if n, err := l.Mover.Sweep(ctx); n != 1 || err != nil {
			t.Error(n, err)
		}
		l.at("cell-1", 1, 10)
	}
}

// The map store goes away at each point. Nobody can decide then, and nothing
// that depends on the decision happens until it is back.
func TestMapStoreAwayDuringAMove(t *testing.T) {
	for _, x := range []struct {
		after string // the store goes away after this call
		state MoveState
		open  State // of the source until the store is back
		in    string
	}{{"stage", Copying, Active, "cell-2"}, {"changes", Following, Active, "cell-2"}, {"fence", Switching, Active, "cell-1"}, {"switch", Switched, Moved, "cell-2"}} {
		l := ready(t, 10)
		cfg := fast
		cfg.Hook = func(p Progress) error {
			if p.Call == x.after && p.Move.State == x.state {
				l.StopStore()
			}
			return nil
		}
		if x.after == "fence" {
			// The switch cannot be asked for, because a call before it fails: the
			// mover knows that the map has not changed and opens the source.
			cfg.Hook = func(p Progress) error {
				if p.Call == "fence" {
					l.StopStore()
					l.lose("changes")
				}
				return nil
			}
		}
		_, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2")
		if x.after == "stage" || x.after == "changes" {
			wantErr(t, x.after, err, ErrUnreachable)
		} else if err == nil {
			t.Errorf("%s: no error", x.after)
		}
		if got := l.state("cell-1", "acme"); got != x.open {
			t.Errorf("%s: the source is %q", x.after, got)
		}
		l.net.Judge = nil
		if err := l.StartStore(); err != nil {
			t.Fatal(err)
		}
		_ = l.clock.Sleep(ctx, 2*time.Second)
		if _, err := l.Mover.Sweep(ctx); err != nil {
			t.Error(err)
		}
		l.at(x.in, map[string]uint64{"cell-1": 1, "cell-2": 2}[x.in], 10)
	}
}

// The answer to the switch never comes, and the store is gone. The customer
// has to wait: opening either cell could be wrong.
func TestUnknownSwitchOpensNothing(t *testing.T) {
	for _, arrives := range []bool{true, false} {
		l := ready(t, 10)
		cfg := fast
		cfg.Hook = func(p Progress) error {
			if p.Call == "status" && p.Cell == "cell-2" && p.Move.State == Switching {
				l.fault("switch", 1, vnet.Fault{LoseAnswer: arrives, LoseRequest: !arrives})
				l.net.Judge = after(l.net.Judge, "switch", l.StopStore)
			}
			return nil
		}
		_, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2")
		if err == nil {
			t.Fatal("no error")
		}
		if a, b := l.state("cell-1", "acme"), l.state("cell-2", "acme"); a != Fenced || b != Staging {
			t.Errorf("arrived %v: the source is %q, the target %q", arrives, a, b)
		}
		l.net.Judge = nil
		if err := l.StartStore(); err != nil {
			t.Fatal(err)
		}
		_ = l.clock.Sleep(ctx, 2*time.Second)
		if _, err := l.Mover.Sweep(ctx); err != nil {
			t.Error(err)
		}
		if arrives {
			l.at("cell-2", 2, 10)
		} else {
			l.at("cell-1", 1, 10)
		}
	}
}

func TestStaleMoverStops(t *testing.T) {
	l := ready(t, 10)
	slept := false
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Call == "fence" && !slept {
			slept = true
			_ = l.clock.Sleep(ctx, 5*time.Second)
			if n, err := l.Mover.Sweep(ctx); n != 1 || err != nil { // somebody else calls it off
				t.Errorf("%d %v", n, err)
			}
		}
		return nil
	}
	_, err := l.NewMover("sleeper", cfg).Move(ctx, "acme", "cell-2")
	wantErr(t, "the sleeper", err, ErrStaleMover)
	l.at("cell-1", 1, 10)
}

func TestSleeperAfterATakeOverThatWentForward(t *testing.T) {
	l := ready(t, 10)
	slept := false
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Move.State == Following && !slept {
			slept = true
			_ = l.clock.Sleep(ctx, 5*time.Second)
			if n, err := l.Mover.Sweep(ctx); n != 1 || err != nil {
				t.Errorf("%d %v", n, err)
			}
		}
		return nil
	}
	_, err := l.NewMover("sleeper", cfg).Move(ctx, "acme", "cell-2")
	wantErr(t, "the sleeper", err, ErrStaleMover)
	l.at("cell-2", 2, 10)
}

// The mover learns that the map has changed after all, and in the same moment
// somebody else takes the move over. It must not go on under the new term as
// if it were its own.
func TestReloadedMoveBelongsToSomebodyElse(t *testing.T) {
	l := ready(t, 10)
	switches, taken := 0, false
	l.net.Judge = func(r *http.Request) vnet.Fault {
		if strings.HasSuffix(r.URL.Path, "/switch") {
			switches++
			return vnet.Fault{LoseRequest: switches > 1, LoseAnswer: switches == 1}
		}
		if strings.HasSuffix(r.URL.Path, "/control/move") && !taken {
			taken = true
			_ = l.clock.Sleep(ctx, 2*time.Second)
			if _, err := l.Store.TakeOver(1, "somebody"); err != nil {
				t.Error(err)
			}
		}
		return vnet.Fault{}
	}
	_, err := l.Mover.Move(ctx, "acme", "cell-2")
	wantErr(t, "reloaded", err, ErrStaleMover)
	if a, b := l.state("cell-1", "acme"), l.state("cell-2", "acme"); a != Fenced || b != Staging {
		t.Errorf("it went on: %q, %q", a, b)
	}
}

// The process of the mover is told to stop while a call is being repeated. It
// leaves at once and leaves the move to the sweeper.
func TestMoverIsToldToStopWhileItWaits(t *testing.T) {
	l := ready(t, 10)
	stop, cancel := context.WithCancel(ctx)
	calls := 0
	l.net.Judge = func(r *http.Request) vnet.Fault {
		if strings.HasSuffix(r.URL.Path, "/stage") {
			calls++
			cancel()
			return vnet.Fault{LoseRequest: true}
		}
		return vnet.Fault{}
	}
	if _, err := l.Mover.Move(stop, "acme", "cell-2"); err == nil || calls != 1 {
		t.Errorf("%d calls, %v", calls, err)
	}
	l.net.Judge = nil
	l.at("cell-1", 1, 10)
	_ = l.clock.Sleep(ctx, 2*time.Second)
	if n, err := l.Mover.Sweep(ctx); n != 1 || err != nil {
		t.Errorf("swept %d, %v", n, err)
	}
	l.at("cell-2", 2, 10)
}

func TestTrimmedLogStartsOver(t *testing.T) {
	l := ready(t, 10)
	copies := 0
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Call == "stage" {
			if copies++; copies == 1 {
				db := l.Cell("cell-1").DB
				_, _, _ = db.Create(Call{"acme", 1}, "late", "x", 1)
				db.Trim(0)
			}
		}
		return nil
	}
	if _, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2"); err != nil || copies != 2 {
		t.Errorf("%d copies, %v", copies, err)
	}
	l.at("cell-2", 2, 11)
}

// Every copy takes longer than the log reaches back. After three more tries
// the move is called off, or it would go on for ever.
func TestLogThatIsAlwaysTooShort(t *testing.T) {
	l := ready(t, 10)
	copies := 0
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Call == "stage" {
			if copies++; copies > 50 {
				return errors.New("still copying")
			}
			db := l.Cell("cell-1").DB
			_, _, _ = db.Create(Call{"acme", 1}, fmt.Sprint("late", copies), "x", 1)
			db.Trim(0)
		}
		return nil
	}
	m, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2")
	wantErr(t, "too short", err, ErrCalledOff)
	if copies != 4 || !strings.Contains(m.Why, "log reaches back") {
		t.Errorf("%d copies, %+v", copies, m)
	}
	l.at("cell-1", 1, 14)
}

// The hook hears how many changes the round has found, not the last one.
func TestGapIsThatOfThisRound(t *testing.T) {
	l := ready(t, 10)
	var gaps []int
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Call == "stage" {
			for i := 0; i < 30; i++ {
				_, _, _ = l.Cell("cell-1").DB.Create(Call{"acme", 1}, fmt.Sprint("w", i), "x", 1)
			}
		}
		if p.Call == "changes" {
			gaps = append(gaps, p.Gap)
		}
		return nil
	}
	if _, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2"); err != nil || fmt.Sprint(gaps) != "[30 0 0]" {
		t.Errorf("%v %v", gaps, err)
	}
}

// The mover's process is told to stop right after the fence. Its last call
// gives the lease back, so that the customer need not wait until it is over.
func TestMoverIsToldToStopAfterTheFence(t *testing.T) {
	l := ready(t, 10)
	stop, cancel := context.WithCancel(ctx)
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Call == "fence" {
			cancel()
		}
		return nil
	}
	if _, err := l.NewMover("m", cfg).Move(stop, "acme", "cell-2"); err == nil || l.state("cell-1", "acme") != Fenced {
		t.Fatalf("%v, %s", err, l.state("cell-1", "acme"))
	}
	if n, err := l.Mover.Sweep(ctx); n != 1 || err != nil { // at once
		t.Errorf("%d %v", n, err)
	}
	l.at("cell-1", 1, 10)
}

// Two sweepers see the same abandoned move, and one is quicker. That is no
// mistake of the other one.
func TestSweeperThatComesSecond(t *testing.T) {
	l := ready(t, 10)
	if _, err := l.Store.Begin("acme", "cell-2", "dead"); err != nil {
		t.Fatal(err)
	}
	_ = l.clock.Sleep(ctx, 2*time.Second)
	first := true
	l.net.Judge = func(r *http.Request) vnet.Fault {
		if strings.HasSuffix(r.URL.Path, "/take-over") && first {
			first = false
			if _, err := l.Store.TakeOver(1, "quicker"); err != nil {
				t.Error(err)
			}
		}
		return vnet.Fault{}
	}
	if n, err := l.Mover.Sweep(ctx); n != 0 || err != nil || first {
		t.Errorf("%d %v", n, err)
	}
}

func TestCustomerTooFastForTheCopy(t *testing.T) {
	l := ready(t, 10)
	n := 0
	cfg := MoverConfig{Timeout: fast.Timeout, Gap: 1, Rounds: 4, Hook: func(p Progress) error {
		for i := 0; (p.Call == "changes" || p.Call == "status") && p.Move.State == Following && i < 5; i++ {
			n++
			_, _, _ = l.Cell("cell-1").DB.Create(Call{"acme", 1}, fmt.Sprint("fast", n), "x", 1)
		}
		return nil
	}}
	m, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2")
	wantErr(t, "too fast", err, ErrCalledOff)
	if !strings.Contains(m.Why, "faster") {
		t.Errorf("%+v", m)
	}
	l.at("cell-1", 1, 10+n)
}

// A copy that differs, for whatever reason, is found before the switch.
func TestDifferentCopiesAreNotSwitched(t *testing.T) {
	l := ready(t, 10)
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Call == "fence" {
			db := l.Cell("cell-2").DB
			db.mu.Lock()
			db.commit(Record{Customer: "acme", Kind: OrderRow, Order: Order{Seq: 3, ID: "acme-3", Cents: 999}})
			db.mu.Unlock()
		}
		return nil
	}
	m, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2")
	wantErr(t, "differs", err, ErrCalledOff)
	if !strings.Contains(m.Why, "differ") {
		t.Errorf("%+v", m)
	}
	l.at("cell-1", 1, 10)
}

func TestCopyThatVanished(t *testing.T) {
	l := ready(t, 10)
	cfg := fast
	cfg.Hook = func(p Progress) error {
		if p.Call == "advance" && p.Move.State == Following { // the target was restored from an old backup
			l.Cell("cell-2").DB = NewDB()
			l.Cell("cell-2").Kill()
			l.Cell("cell-2").Revive(ctx)
		}
		return nil
	}
	_, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2")
	wantErr(t, "vanished", err, ErrCalledOff)
	l.at("cell-1", 1, 10)
}

// There and back again, before the first move has cleaned up. Its clean-up
// must not delete the rows of the customer that has come back.
func TestThereAndBackAgain(t *testing.T) {
	l := ready(t, 10)
	for _, to := range []string{"cell-2", "cell-1"} {
		if _, err := l.Mover.Move(ctx, "acme", to); err != nil {
			t.Fatal(err)
		}
	}
	l.at("cell-1", 3, 10)
	_ = l.clock.Sleep(ctx, time.Minute)
	if n, err := l.Mover.Sweep(ctx); n != 2 || err != nil {
		t.Errorf("%d %v", n, err)
	}
	l.at("cell-1", 3, 10)
	if len(l.Store.Moves()) != 0 {
		t.Error("not over")
	}
}

func TestCleaningNeedsTheCell(t *testing.T) {
	l := ready(t, 1)
	if _, err := l.Mover.Move(ctx, "acme", "cell-2"); err != nil {
		t.Fatal(err)
	}
	_ = l.clock.Sleep(ctx, time.Minute)
	l.Cell("cell-1").Kill()
	n, err := l.Mover.Sweep(ctx)
	wantErr(t, "the source is down", err, ErrUnreachable)
	if n != 1 {
		t.Errorf("%d", n)
	}
}

func TestStoppedMoverTouchesNothing(t *testing.T) {
	l := ready(t, 10)
	cfg := fast
	power := errors.New("power cut")
	cfg.Hook = func(p Progress) error {
		if p.Call == "fence" {
			return power
		}
		return nil
	}
	_, err := l.NewMover("m", cfg).Move(ctx, "acme", "cell-2")
	wantErr(t, "stopped", err, power)
	if l.state("cell-1", "acme") != Fenced {
		t.Error("a dead mover opened the source")
	}
}
