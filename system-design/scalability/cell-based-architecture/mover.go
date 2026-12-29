// The mover takes a customer from one cell to another while the customer
// keeps working:
//
//  1. copy    a snapshot goes to the target, page by page
//  2. follow  the target repeats the source's commit log until the gap is small
//  3. switch  the source is fenced, the rest is copied, both copies are
//     compared, the map changes, the target opens
//  4. clean   the source becomes a forwarding address; its rows go later
//
// Each step is in the journal before it starts, so a mover may die at any
// point. Until the map has changed, a move can be called off. After that it
// can only go forward. There is no point in between, because the map and the
// journal change in one commit.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"math"
	"net/http"
	"time"
)

// Unsafe switches off what makes a move safe. Only the worked examples and
// the regression tests set it, to show what happens then.
type Unsafe struct {
	SkipLog    bool          // copy a backup, then switch: forget what was written meanwhile
	SkipFence  bool          // open the target while the source still takes writes
	Overlap    time.Duration // SkipFence: how long both are open
	LeaveKeys  bool          // do not copy the idempotency keys
	LeaveQueue bool          // do not copy the waiting jobs
}

// MoverConfig sets the pace of a mover. Zero values get the defaults shown.
type MoverConfig struct {
	Page    int           // rows per call (500)
	Gap     int           // changes left when the switch may start (20)
	Rounds  int           // of following the log before giving up (200)
	Again   int           // copies from the start, because the log was too short, before giving up (3)
	Tries   int           // of each call (3)
	Backoff time.Duration // between two tries (20 ms)
	Timeout time.Duration // of one call (1 s)
	Unsafe  Unsafe
	// Hook is called after every call that succeeded, with the state of the
	// move and the name of the call. An error stops the mover on the spot, as
	// a crash would. Tests also use it to let time pass.
	Hook func(p Progress) error
}

func (c MoverConfig) withDefaults() MoverConfig {
	c.Page, c.Gap, c.Rounds, c.Tries = orDefault(c.Page, 500), orDefault(c.Gap, 20), orDefault(c.Rounds, 200), orDefault(c.Tries, 3)
	c.Again, c.Backoff, c.Timeout = orDefault(c.Again, 3), orDefault(c.Backoff, 20*time.Millisecond), orDefault(c.Timeout, time.Second)
	return c
}

// Progress is what a mover has just done.
type Progress struct {
	Move   Move
	Call   string // such as "fence"
	Cell   string // that was called; empty: the map store
	Copied int    // rows sent to the target so far
	Gap    int    // changes that the target did not have, after "changes"
}

// Mover carries out moves. Several can run; the journal gives each move to
// one of them at a time.
type Mover struct {
	Name  string
	cfg   MoverConfig
	clock Clock
	log   *slog.Logger
	store caller
	cells signer
	net   http.RoundTripper
}

// journey is one mover's work on one move.
type journey struct {
	*Mover
	ctx    context.Context
	m      Move
	step   uint64
	urls   map[string][]string
	copied int
	gap    int
	again  int       // copies that had to start over
	renew  time.Time // when half of the lease is over
	asked  bool      // the map store has been asked to switch, so perhaps it has
}

// ErrCalledOff means that the customer is still in the old cell, open and
// complete.
var ErrCalledOff = failure(http.StatusConflict, "called_off", "the move was called off, the customer stays where it was")

// errStopped wraps the error of a hook: the mover is dead.
var errStopped = errors.New("the mover stopped")

// Move takes a customer to another cell. When it returns nil, the customer
// is served there, and the old cell forwards. ErrCalledOff means that nothing
// has changed. After any other error the journal knows what is left to do,
// and Sweep does it.
func (mv *Mover) Move(ctx context.Context, customer, to string) (Move, error) {
	m, err := controlCall[Move](ctx, mv.store, "begin", storeCall{Customer: customer, To: to, Mover: mv.Name})
	if err != nil {
		return Move{}, err
	}
	return mv.travel(ctx, m)
}

// Sweep looks through the journal for moves whose mover has gone, and for
// rows that may be deleted by now, and brings them to an end. It returns how
// many moves it worked on.
func (mv *Mover) Sweep(ctx context.Context) (int, error) {
	a, err1 := mv.sweep(ctx, true)
	b, err2 := mv.sweep(ctx, false)
	return a + b, errors.Join(err1, err2)
}

// sweep does half of it: either the moves that keep a customer waiting, which
// take a few calls each, or the others, which may take minutes. The platform
// runs the halves next to each other, so that nobody waits for the copy of
// somebody else.
func (mv *Mover) sweep(ctx context.Context, waiting bool) (n int, err error) {
	moves, err := controlCall[[]Move](ctx, mv.store, "moves", storeCall{})
	if err != nil {
		return 0, err
	}
	for _, m := range moves {
		now := mv.clock.Now()
		if m.State.waiting() != waiting || now.Before(m.Lease) || (m.State == Cleaning && now.Before(m.CleanAt)) {
			continue
		}
		taken, e := controlCall[Move](ctx, mv.store, "take-over", storeCall{ID: m.ID, Mover: mv.Name})
		if errors.Is(e, ErrState) {
			continue // somebody else was quicker
		}
		if e == nil {
			n++
			_, e = mv.travel(ctx, taken)
		}
		if e != nil && !errors.Is(e, ErrCalledOff) {
			err = errors.Join(err, fmt.Errorf("move %d: %w", m.ID, e))
		}
	}
	return n, err
}

// goodbye is how long a mover that has to stop may take to give up its lease.
const goodbye = time.Second

// travel works on a move from wherever the journal says it is.
func (mv *Mover) travel(ctx context.Context, m Move) (Move, error) {
	j := &journey{Mover: mv, ctx: ctx, urls: map[string][]string{}}
	j.take(m)
	err := j.run()
	if err != nil && !errors.Is(err, errStopped) && !errors.Is(err, ErrCalledOff) {
		// Tried once, for the good case that only a cell is down. If the mover
		// was told to stop, ctx is over, and this last call is still worth it:
		// a customer may be waiting for the next mover.
		last, cancel := mv.clock.WithTimeout(context.WithoutCancel(ctx), goodbye)
		_, _ = controlCall[Move](last, mv.store, "let-go", storeCall{ID: j.m.ID, Term: j.m.Term})
		cancel()
	}
	level := slog.LevelInfo
	if err != nil {
		level = slog.LevelWarn
	}
	mv.log.Log(ctx, level, "move", "id", j.m.ID, "term", j.m.Term, "mover", mv.Name, "customer", j.m.Customer, "from", j.m.From, "to", j.m.To,
		"state", j.m.State, "copied", j.copied, "why", j.m.Why, "error", err)
	return j.m, err
}

// take makes m the state of the journey.
func (j *journey) take(m Move) {
	now := j.clock.Now()
	j.m, j.renew = m, now.Add(m.Lease.Sub(now)/2)
}

func (j *journey) run() error {
	cells, err := controlCall[[]CellStatus](j.ctx, j.store, "cells", storeCall{})
	if err != nil {
		return err
	}
	for _, c := range cells {
		j.urls[c.Name] = c.URLs
	}
	if j.m.State == Switching {
		// Somebody died while the customer was fenced, and the customer has
		// been waiting since. Opening the source again takes one call to one
		// cell. Going on would take more, and could fail.
		if err := j.callOff("the mover died while the customer was waiting"); err != nil {
			return err
		}
	}
	for {
		switch j.m.State {
		case Copying:
			err = j.copy()
		case Following:
			err = j.follow()
		case Switching:
			err = j.change()
		case Switched:
			err = j.open()
		case Cleaning:
			if j.clock.Now().Before(j.m.CleanAt) {
				return nil
			}
			// The lease ended when the cleaning began, so a sweeper may have taken
			// over since. Then it does the rest; the customer has been moved.
			if err = j.clean(); errors.Is(err, ErrStaleMover) {
				return nil
			}
		case Aborting:
			return j.undo()
		default: // Done
			return nil
		}
		if err == nil {
			continue
		}
		if !j.m.State.beforeSwitch() || errors.Is(err, errStopped) || errors.Is(err, ErrStaleMover) || j.ctx.Err() != nil {
			return err
		}
		if err := j.callOff(err.Error()); err != nil {
			return err
		}
	}
}

// temporary reports whether asking again may help. After ErrDeadline the call
// may have been carried out, so every call must be safe to repeat.
func temporary(err error) bool { return errors.Is(err, ErrDeadline) || errors.Is(err, ErrUnreachable) }

// retry runs one call up to Tries times and reports success to the hook.
func (j *journey) retry(cell, call string, f func() error) (err error) {
	for try := 0; try < j.cfg.Tries; try++ {
		if try > 0 && j.clock.Sleep(j.ctx, j.cfg.Backoff) != nil {
			return err
		}
		if err = f(); !temporary(err) {
			break
		}
	}
	if err != nil {
		return fmt.Errorf("%s: %w", call, err)
	}
	if j.cfg.Hook != nil {
		if e := j.cfg.Hook(Progress{j.m, call, cell, j.copied, j.gap}); e != nil {
			return fmt.Errorf("%w: %w", errStopped, e)
		}
	}
	return nil
}

// ask sends a command about the customer to a cell. Each try has a new
// number, so if the first one arrives late, after the second, it is refused.
func (j *journey) ask(cell, op string, q step) (out copied, err error) {
	if (j.m.State == Copying || j.m.State == Following) && !j.clock.Now().Before(j.renew) {
		if err := j.write(j.m.State); err != nil { // for the lease
			return out, err
		}
	}
	c := caller{signer: j.cells, to: cell, urls: func() []string { return j.urls[cell] }, transport: j.net, timeout: j.cfg.Timeout}
	q.Customer = j.m.Customer
	err = j.retry(cell, op, func() (err error) {
		j.step++
		q.Token = Token{j.m.ID, j.m.Term, j.step}
		out, err = controlCall[copied](j.ctx, c, op, q)
		if err == nil && op == "changes" {
			j.gap = len(out.Rows) + out.More // before the hook looks at it
		}
		return err
	})
	return out, err
}

// journal sends a call about the move to the map store and takes over the
// state that it returns.
func (j *journey) journal(op string, q storeCall) error {
	q.ID, q.Term = j.m.ID, j.m.Term
	var got Move
	return j.retry("", op, func() (err error) {
		got, err = controlCall[Move](j.ctx, j.store, op, q)
		switch {
		case err != nil:
			return err
		case got.Term != j.m.Term:
			return ErrStaleMover
		}
		j.take(got)
		return nil
	})
}

func (j *journey) write(s MoveState) error { return j.journal("advance", storeCall{State: s}) }

// copy is step 1. Writes go on while the pages are read, so a page may hold
// rows that are newer than the position from which the log is followed. That
// does no harm: the log holds whole rows, and it ends with the newest.
func (j *journey) copy() error {
	page, err := j.ask(j.m.From, "snapshot", step{Limit: j.cfg.Page})
	if err != nil {
		return err
	}
	from := page.End
	last := int64(math.MaxInt64)
	if j.cfg.Unsafe.SkipLog {
		out, err := j.ask(j.m.From, "status", step{})
		if err != nil {
			return err
		}
		last = int64(out.Digest.Orders) // a backup shows one moment
	}
	if _, err := j.ask(j.m.To, "stage", step{From: from}); err != nil {
		return err
	}
	for {
		for n := len(page.Rows); n > 0 && page.Rows[n-1].Seq > last; n-- {
			page.Rows = page.Rows[:n-1]
		}
		if err := j.send(from, from, page.Rows); err != nil {
			return err
		}
		if len(page.Rows) < j.cfg.Page {
			break // not "until a page is empty": a busy customer always has one row more
		}
		if page, err = j.ask(j.m.From, "snapshot", step{After: page.Rows[len(page.Rows)-1].Seq, Limit: j.cfg.Page}); err != nil {
			return err
		}
	}
	return j.write(Following)
}

func (j *journey) send(from, end uint64, rows []Order) error {
	for i := range rows {
		if j.cfg.Unsafe.LeaveKeys {
			rows[i].Key = ""
		}
		if j.cfg.Unsafe.LeaveQueue {
			rows[i].Queued = false
		}
	}
	_, err := j.ask(j.m.To, "import", step{From: from, End: end, Rows: rows})
	j.copied += len(rows)
	return err
}

// catchUp copies changes until enough says that a round was the last one, and
// returns the position that the target has reached.
func (j *journey) catchUp(enough func(changes copied) bool) (at uint64, err error) {
	out, err := j.ask(j.m.To, "status", step{})
	if err != nil {
		return 0, err
	}
	if out.Owner.State != Staging {
		return 0, fmt.Errorf("%w: the copy in %s is gone", ErrState, j.m.To)
	}
	at = out.Owner.Applied
	for round := 0; round < j.cfg.Rounds; round++ {
		changes, err := j.ask(j.m.From, "changes", step{From: at, Limit: j.cfg.Page})
		if err != nil {
			return 0, err
		}
		if err := j.send(at, changes.End, changes.Rows); err != nil {
			return 0, err
		}
		at = changes.End
		if enough(changes) {
			return at, nil
		}
	}
	return 0, fmt.Errorf("%w: the customer writes faster than the copy follows", ErrState)
}

// follow is step 2.
func (j *journey) follow() error {
	if j.cfg.Unsafe.SkipLog {
		return j.write(Switching)
	}
	_, err := j.catchUp(func(copied) bool { return j.gap <= j.cfg.Gap })
	if errors.Is(err, ErrLogGone) {
		if j.again++; j.again > j.cfg.Again {
			return fmt.Errorf("%w: the copy takes longer than the log reaches back", ErrState)
		}
		return j.write(Copying) // start over with a new snapshot
	}
	if err != nil {
		return err
	}
	return j.write(Switching)
}

// change is the first half of step 3, up to the change of the map. The
// customer waits from the fence on.
func (j *journey) change() error {
	var fence copied
	var err error
	if !j.cfg.Unsafe.SkipFence {
		if fence, err = j.ask(j.m.From, "fence", step{Epoch: j.m.Epoch}); err != nil {
			return err
		}
	}
	// The fence is a commit like any other. Whatever was accepted before it is
	// in the log now, up to position fence.End, and nothing can follow.
	enough := func(changes copied) bool { return changes.More == 0 && changes.End >= fence.End }
	var end uint64
	if j.cfg.Unsafe.SkipLog {
		out, e := j.ask(j.m.To, "status", step{})
		end, err = out.Owner.Applied, e
	} else {
		end, err = j.catchUp(enough)
	}
	if err == nil && j.cfg.Unsafe == (Unsafe{}) {
		err = j.compare()
	}
	if err != nil {
		return err
	}
	j.asked = true
	return j.journal("switch", storeCall{End: end})
}

// compare makes sure that both copies hold the same rows. It costs two small
// calls and turns every mistake in the copying into a move that is called
// off.
func (j *journey) compare() error {
	a, err := j.ask(j.m.From, "status", step{})
	if err != nil {
		return err
	}
	b, err := j.ask(j.m.To, "status", step{})
	if err != nil {
		return err
	}
	if a.Digest != b.Digest {
		return fmt.Errorf("%w: the copies differ: %+v and %+v", ErrState, a.Digest, b.Digest)
	}
	return nil
}

// open is the second half of step 3 and the beginning of step 4. From here
// on every step is repeated until it works.
func (j *journey) open() error {
	epoch := j.m.Epoch + 1
	if _, err := j.ask(j.m.To, "activate", step{Epoch: epoch, End: j.m.End}); err != nil {
		return err
	}
	if j.cfg.Unsafe.SkipFence {
		_ = j.clock.Sleep(j.ctx, j.cfg.Unsafe.Overlap)
		if _, err := j.ask(j.m.From, "fence", step{Epoch: j.m.Epoch}); err != nil {
			return err
		}
	}
	if _, err := j.ask(j.m.From, "leave", step{Epoch: epoch, To: j.m.To}); err != nil {
		return err
	}
	return j.write(Cleaning)
}

// clean is the rest of step 4, after the safety period.
func (j *journey) clean() error {
	// A newer move may have brought the customer back to this cell. Then the
	// rows are not ours to delete, and there is nothing left to do.
	if _, err := j.ask(j.m.From, "drop", step{}); err != nil && !errors.Is(err, ErrStaleMover) {
		return err
	}
	return j.write(Done)
}

// callOff ends a move that has not changed the map. The journal decides
// whether that is still so: if the map has changed after all (the answer to
// the switch was lost), the move goes forward.
func (j *journey) callOff(why string) error {
	err := j.journal("abort", storeCall{Why: why})
	if errors.Is(err, ErrSwitched) {
		return j.journal("move", storeCall{})
	}
	if err != nil {
		// Nobody knows now what the journal says. If this mover has never asked
		// for the switch, the map cannot have changed: another mover that finds
		// "switching" always calls the move off. So the customer need not wait
		// until the map store is back.
		if temporary(err) && j.m.State == Switching && !j.asked {
			_, e := j.ask(j.m.From, "unfence", step{Epoch: j.m.Epoch})
			err = errors.Join(err, e)
		}
		return err
	}
	return j.undo()
}

// undo opens the source again and throws the copy away. Both commands are
// sent in any case, also when there is nothing to undo: they carry the
// newest token, and with it they shut out late commands of an older mover.
func (j *journey) undo() error {
	if _, err := j.ask(j.m.From, "unfence", step{Epoch: j.m.Epoch}); err != nil {
		return err
	}
	if _, err := j.ask(j.m.To, "drop", step{}); err != nil {
		return err
	}
	if err := j.write(Aborted); err != nil {
		return err
	}
	return fmt.Errorf("%w: %s", ErrCalledOff, j.m.Why)
}
