// The release controller brings a new version to one cell, waits and looks,
// then to one more, then to two, four and so on. The smallest cell goes
// first. Cells with the new version are compared with cells that do not have
// it: the same minutes, the same weather. If one of them does worse, all of
// them get the old version back, without a human.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"errors"
	"fmt"
	"sort"
	"sync"
	"time"
)

// Fleet is what the controller needs from the cells.
type Fleet interface {
	// Sizes returns the number of customers per cell.
	Sizes(ctx context.Context) (map[string]int, error)
	Deploy(ctx context.Context, cell, version string) error
	// Health sums up a cell since a moment.
	Health(ctx context.Context, cell string, since time.Time) (Health, error)
}

// ReleaseConfig sets the pace. Zero values get the defaults shown.
type ReleaseConfig struct {
	Bake  time.Duration // wait after each wave (30 min)
	Check time.Duration // between two looks (1 min)
	// AllAtOnce skips the waves. The worked examples compare with it.
	AllAtOnce bool
}

func (c ReleaseConfig) withDefaults() ReleaseConfig {
	c.Bake, c.Check = orDefault(c.Bake, 30*time.Minute), orDefault(c.Check, time.Minute)
	return c
}

// ReleaseEvent is one line in the diary of a release.
type ReleaseEvent struct {
	At   time.Time `json:"at"`
	What string    `json:"what"` // Deployed, Failed, RolledBack, TakenBack or Finished
	Cell string    `json:"cell,omitempty"`
	Why  string    `json:"why,omitempty"`
}

// What can happen to a release.
const (
	Deployed   = "deployed"    // Cell has the new version
	Failed     = "failed"      // Why: what was worse than usual
	RolledBack = "rolled back" // Cell has the old version again
	TakenBack  = "taken back"  // all cells have it again: the end
	Finished   = "finished"    // every cell has the new version: the end
)

// Release is one version on its way through the cells. Step moves it on;
// between two steps it does nothing, so whoever calls Step sets the time.
type Release struct {
	Version string
	cfg     ReleaseConfig
	clock   Clock
	fleet   Fleet

	waves  [][]string
	wave   int
	due    time.Time            // when the current wave has baked
	before Health               // of all cells, in the time before the release
	at     map[string]time.Time // cells that have it, and since when
	old    map[string]string    // what they had before
	undo   []string             // still to be rolled back

	mu     sync.Mutex // for what others read while the release runs
	events []ReleaseEvent
	failed bool
	over   bool
}

// NewRelease plans the waves. Cells that run the version already, because an
// earlier controller has died, count as deployed now: they bake with the
// first wave.
func NewRelease(ctx context.Context, clock Clock, fleet Fleet, version string, cfg ReleaseConfig) (*Release, error) {
	r := &Release{Version: version, cfg: cfg.withDefaults(), clock: clock, fleet: fleet, at: map[string]time.Time{}, old: map[string]string{}}
	now := clock.Now()
	sizes, err := fleet.Sizes(ctx)
	if err != nil {
		return nil, err
	}
	var todo []string
	for cell := range sizes {
		h, err := fleet.Health(ctx, cell, now.Add(-r.cfg.Bake))
		if err != nil {
			return nil, fmt.Errorf("%s: no release while a cell does not answer: %w", cell, err)
		}
		if h.Version == version {
			r.at[cell] = now
			continue
		}
		r.before = r.before.add(h)
		r.old[cell] = h.Version
		todo = append(todo, cell)
	}
	if len(r.old) == 0 {
		return nil, fmt.Errorf("%w: every cell runs %s already", ErrState, version)
	}
	sort.Slice(todo, func(i, j int) bool {
		if sizes[todo[i]] != sizes[todo[j]] {
			return sizes[todo[i]] < sizes[todo[j]]
		}
		return todo[i] < todo[j]
	})
	for cell := range r.at { // found with the new version: go back to what the others run
		r.old[cell] = r.old[todo[0]]
	}
	if r.cfg.AllAtOnce {
		r.waves = [][]string{todo}
		return r, nil
	}
	for i, n := 0, 1; i < len(todo); {
		end := min(i+n, len(todo))
		r.waves = append(r.waves, todo[i:end])
		if len(r.waves) > 1 { // 1, 1, 2, 4, ...
			n *= 2
		}
		i = end
	}
	return r, nil
}

// Failed reports whether the version was taken back.
func (r *Release) Failed() bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.failed
}

// Events returns the diary so far.
func (r *Release) Events() []ReleaseEvent {
	r.mu.Lock()
	defer r.mu.Unlock()
	return append([]ReleaseEvent{}, r.events...)
}

func (r *Release) isOver() bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.over
}

func (r *Release) note(what, cell, why string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.events = append(r.events, ReleaseEvent{r.clock.Now(), what, cell, why})
	r.failed = r.failed || what == Failed
	r.over = r.over || what == Finished || what == TakenBack
}

// Step does what is due now. It returns true when the release is over, one
// way or the other. An error means that a rollback is not complete: call it
// again.
func (r *Release) Step(ctx context.Context) (over bool, err error) {
	if r.Failed() {
		return r.rollback(ctx)
	}
	if why := r.worse(ctx); why != "" {
		return r.fail(ctx, why)
	}
	if now := r.clock.Now(); now.Before(r.due) || (r.quiet(ctx) && now.Before(r.due.Add(2*r.cfg.Bake))) {
		return false, nil
	}
	if r.wave == len(r.waves) {
		r.note(Finished, "", "")
		return true, nil
	}
	for _, cell := range r.waves[r.wave] {
		r.at[cell] = r.clock.Now()
		if err := r.fleet.Deploy(ctx, cell, r.Version); err != nil {
			// The answer may have been lost, so the cell counts as changed.
			return r.fail(ctx, fmt.Sprintf("%s: deploy: %v", cell, err))
		}
		r.note(Deployed, cell, "")
	}
	r.wave++
	r.due = r.clock.Now().Add(r.cfg.Bake)
	return false, nil
}

// quiet reports whether a cell of the last wave has had too little traffic to
// say anything. A cell in which nobody orders proves nothing, so such a wave
// gets up to three times the bake time.
func (r *Release) quiet(ctx context.Context) bool {
	if r.wave == 0 {
		return false
	}
	for _, cell := range r.waves[r.wave-1] {
		if h, err := r.fleet.Health(ctx, cell, r.at[cell]); err == nil && h.Requests < enoughRequests {
			return true
		}
	}
	return false
}

func (r *Release) fail(ctx context.Context, why string) (bool, error) {
	r.note(Failed, "", why)
	for cell := range r.at {
		r.undo = append(r.undo, cell)
	}
	sort.Strings(r.undo)
	return r.rollback(ctx)
}

func (r *Release) rollback(ctx context.Context) (over bool, err error) {
	var left []string
	for _, cell := range r.undo {
		if e := r.fleet.Deploy(ctx, cell, r.old[cell]); e != nil {
			err = errors.Join(err, fmt.Errorf("%s still has %s: %w", cell, r.Version, e))
			left = append(left, cell)
			continue
		}
		r.note(RolledBack, cell, "")
	}
	r.undo = left
	if len(left) > 0 {
		return false, err
	}
	r.note(TakenBack, "", "")
	return true, nil
}

// worse compares every changed cell with the unchanged ones over the same
// time. Each is judged alone: in a sum, one bad cell would hide among the
// good ones. When no unchanged cell is left, the time before the release has
// to do as the yardstick, and a changed cell that does not answer counts as
// worse.
func (r *Release) worse(ctx context.Context) string {
	cells := make([]string, 0, len(r.at))
	for cell := range r.at {
		cells = append(cells, cell)
	}
	sort.Strings(cells)
	for _, cell := range cells {
		// Only the last bake time counts. Otherwise the good hours before would
		// hide a cell that starts to fail late.
		since := r.at[cell]
		if last := r.clock.Now().Add(-r.cfg.Bake); last.After(since) {
			since = last
		}
		now, err := r.fleet.Health(ctx, cell, since)
		if err != nil {
			return cell + ": gives no health report"
		}
		var usual Health
		for other := range r.old {
			if _, changed := r.at[other]; !changed {
				if h, err := r.fleet.Health(ctx, other, since); err == nil {
					usual = usual.add(h)
				}
			}
		}
		if usual.Requests == 0 {
			usual = r.before
		}
		if why := compare(now, usual); why != "" {
			return cell + ": " + why
		}
	}
	return ""
}

// It takes this many requests to say anything about a cell, and this many
// errors to call them more than bad luck.
const (
	enoughRequests = 50
	enoughErrors   = 5
)

// compare judges a changed cell. Doing twice as badly as usual is not enough:
// with few errors that happens by chance, so there is a floor.
func compare(now, usual Health) string {
	if now.Requests < enoughRequests {
		return "" // too early to say
	}
	if rate, normal := share(now.Errors, now.Requests), share(usual.Errors, usual.Requests); now.Errors >= enoughErrors && rate > 2*normal+0.005 {
		return fmt.Sprintf("%.1f%% of requests fail, usual are %.1f%%", 100*rate, 100*normal)
	}
	if failing, normal := share(now.Failing, now.Customers), share(usual.Failing, usual.Customers); now.Failing > 0 && failing > 2*normal {
		return fmt.Sprintf("%d of %d customers are cut off", now.Failing, now.Customers)
	}
	return ""
}

// Run steps through a release until it is over or ctx ends.
func (r *Release) Run(ctx context.Context) error {
	for {
		over, err := r.Step(ctx)
		if over || ctx.Err() != nil {
			return errors.Join(err, ctx.Err())
		}
		if err := r.clock.Sleep(ctx, r.cfg.Check); err != nil {
			return err
		}
	}
}
