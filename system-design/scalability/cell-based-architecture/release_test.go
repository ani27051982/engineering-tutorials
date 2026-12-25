// Tests of the release controller against cells whose health is typed in.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
)

// paper is a fleet whose health is a function of cell, version and time.
type paper struct {
	clock   *vclock.Clock
	sizes   map[string]int
	version map[string]string
	health  func(cell, version string, since time.Time) (Health, error)
	deploy  func(cell, version string) error
}

func newPaper(sizes ...int) *paper {
	p := &paper{clock: vclock.New(), sizes: map[string]int{}, version: map[string]string{}}
	for i, n := range sizes {
		name := fmt.Sprintf("cell-%d", i+1)
		p.sizes[name], p.version[name] = n, "v1"
	}
	p.health = func(string, string, time.Time) (Health, error) {
		return Health{Requests: 1000, Errors: 1, Customers: 100}, nil
	}
	p.deploy = func(string, string) error { return nil }
	return p
}

func (p *paper) Sizes(context.Context) (map[string]int, error) {
	if p.sizes == nil {
		return nil, ErrUnreachable
	}
	return p.sizes, nil
}

func (p *paper) Deploy(_ context.Context, cell, version string) error {
	if err := p.deploy(cell, version); err != nil {
		return err
	}
	p.version[cell] = version
	return nil
}

func (p *paper) Health(_ context.Context, cell string, since time.Time) (Health, error) {
	h, err := p.health(cell, p.version[cell], since)
	h.Version = p.version[cell]
	return h, err
}

func (p *paper) diary(r *Release) string {
	var out []string
	for _, e := range r.Events() {
		out = append(out, strings.TrimSpace(fmt.Sprintf("%v %s %s", e.At.Sub(vclock.Epoch), e.What, e.Cell)))
	}
	return strings.Join(out, "; ")
}

func TestReleaseWaves(t *testing.T) {
	p := newPaper(50, 40, 30, 20, 10, 60, 60)
	r, err := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{Bake: 10 * time.Minute, Check: time.Minute})
	if err != nil {
		t.Fatal(err)
	}
	if err := r.Run(ctx); err != nil || r.Failed() || !r.isOver() {
		t.Fatal(err)
	}
	want := "0s deployed cell-5; 10m0s deployed cell-4; 20m0s deployed cell-3; 20m0s deployed cell-2; " +
		"30m0s deployed cell-1; 30m0s deployed cell-6; 30m0s deployed cell-7; 40m0s finished"
	if got := p.diary(r); got != want {
		t.Errorf("%s", got)
	}
	if _, err := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{}); !errors.Is(err, ErrState) {
		t.Errorf("the same release again: %v", err)
	}
}

func TestReleaseTakesBackTheWorseOne(t *testing.T) {
	for name, bad := range map[string]Health{
		"errors":                    {Requests: 1000, Errors: 20, Customers: 100},
		"a few customers are out":   {Requests: 1000, Errors: 4, Customers: 100, Failing: 1},
		"no health report any more": {},
	} {
		p := newPaper(1, 2, 3)
		p.health = func(cell, version string, _ time.Time) (Health, error) {
			if version == "v2" && p.clock.Since() >= 12*time.Minute { // when two cells have it
				if bad.Requests == 0 {
					return bad, ErrUnreachable
				}
				return bad, nil
			}
			return Health{Requests: 1000, Errors: 1, Customers: 100}, nil
		}
		r, err := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{Bake: 10 * time.Minute, Check: time.Minute})
		if err != nil {
			t.Fatal(err)
		}
		if err := r.Run(ctx); err != nil || !r.Failed() {
			t.Errorf("%s: %v %v", name, err, r.Failed())
		}
		want := "0s deployed cell-1; 10m0s deployed cell-2; 12m0s failed; 12m0s rolled back cell-1; 12m0s rolled back cell-2; 12m0s taken back"
		if got := p.diary(r); got != want {
			t.Errorf("%s: %s", name, got)
		}
		for cell, v := range p.version {
			if v != "v1" {
				t.Errorf("%s: %s has %s", name, cell, v)
			}
		}
	}
}

// With all cells changed there is nothing to compare with but the time
// before. Bad weather that was there before is not the release's fault.
func TestReleaseEverywhereIsComparedWithBefore(t *testing.T) {
	for _, x := range []struct {
		before, after int
		failed        bool
	}{{50, 60, false}, {50, 200, true}} {
		p := newPaper(5)
		p.health = func(_, version string, _ time.Time) (Health, error) {
			if version == "v2" {
				return Health{Requests: 1000, Errors: x.after, Customers: 9}, nil
			}
			return Health{Requests: 1000, Errors: x.before, Customers: 9}, nil
		}
		r, _ := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{AllAtOnce: true, Bake: time.Minute, Check: time.Second})
		if err := r.Run(ctx); err != nil || r.Failed() != x.failed {
			t.Errorf("%+v: %v %v", x, err, r.Failed())
		}
	}
}

func TestReleaseThatFindsCellsWithTheVersion(t *testing.T) {
	p := newPaper(1, 2, 3) // an earlier controller has died after two cells
	p.version["cell-2"], p.version["cell-3"] = "v2", "v2"
	p.health = func(_, version string, _ time.Time) (Health, error) {
		if version == "v2" {
			return Health{Requests: 1000, Errors: 900, Customers: 9}, nil
		}
		return Health{Requests: 1000, Customers: 9}, nil
	}
	r, err := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{})
	if err != nil {
		t.Fatal(err)
	}
	if over, err := r.Step(ctx); !over || err != nil {
		t.Errorf("%v %v", over, err)
	}
	if p.version["cell-2"] != "v1" || p.version["cell-3"] != "v1" {
		t.Errorf("%v", p.version)
	}
}

func TestReleaseWithCellsThatDoNotAnswer(t *testing.T) {
	p := newPaper(1, 2)
	p.health = func(string, string, time.Time) (Health, error) { return Health{}, ErrUnreachable }
	if _, err := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{}); !errors.Is(err, ErrUnreachable) {
		t.Errorf("start with a dead cell: %v", err)
	}
	p.sizes = nil
	if _, err := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{}); !errors.Is(err, ErrUnreachable) {
		t.Errorf("start without a map store: %v", err)
	}

	p = newPaper(1, 2)
	tries := 0
	p.deploy = func(_, version string) error { // the answer to the deployment is lost, and two rollbacks fail
		if version == "v2" {
			return ErrDeadline
		}
		if tries++; tries < 3 {
			return ErrUnreachable
		}
		return nil
	}
	r, err := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{Check: time.Second})
	if err != nil {
		t.Fatal(err)
	}
	if over, err := r.Step(ctx); over || !errors.Is(err, ErrUnreachable) {
		t.Errorf("%v %v", over, err)
	}
	if err := r.Run(ctx); err != nil || !r.isOver() || tries != 3 {
		t.Errorf("%v after %d tries", err, tries)
	}
}

func TestReleaseStopsWithItsContext(t *testing.T) {
	p := newPaper(1, 2)
	r, _ := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{})
	gone, cancel := context.WithCancel(ctx)
	cancel()
	if err := r.Run(gone); !errors.Is(err, context.Canceled) {
		t.Errorf("%v", err)
	}
	r, _ = NewRelease(ctx, p.clock, p, "v3", ReleaseConfig{Check: time.Hour})
	short, cancel := p.clock.WithTimeout(ctx, time.Minute)
	defer cancel()
	if err := r.Run(short); !errors.Is(err, context.DeadlineExceeded) || r.isOver() {
		t.Errorf("%v", err)
	}
}

// Nobody orders in the first cell. It passes, but not quickly.
func TestReleaseWaitsLongerForAQuietCell(t *testing.T) {
	p := newPaper(1, 2)
	p.health = func(cell, _ string, _ time.Time) (Health, error) {
		if cell == "cell-1" && p.clock.Since() < 15*time.Minute {
			return Health{Requests: 49}, nil
		}
		return Health{Requests: 1000, Customers: 9}, nil
	}
	r, _ := NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{Bake: 10 * time.Minute, Check: time.Minute})
	if err := r.Run(ctx); err != nil {
		t.Fatal(err)
	}
	if got := p.diary(r); got != "0s deployed cell-1; 15m0s deployed cell-2; 25m0s finished" {
		t.Error(got)
	}
	p = newPaper(1)
	p.health = func(string, string, time.Time) (Health, error) { return Health{}, nil }
	r, _ = NewRelease(ctx, p.clock, p, "v2", ReleaseConfig{Bake: 10 * time.Minute, Check: time.Minute})
	if err := r.Run(ctx); err != nil || p.clock.Since() != 30*time.Minute {
		t.Errorf("%v after %v", err, p.clock.Since())
	}
}

func TestCompare(t *testing.T) {
	usual := Health{Requests: 10_000, Errors: 100, Customers: 1000, Failing: 2}
	for _, x := range []struct {
		now   Health
		worse bool
	}{{Health{Requests: 49, Errors: 49}, false}, {Health{Requests: 60, Errors: 4}, false}, {Health{Requests: 1000, Errors: 25}, false}, {Health{Requests: 1000, Errors: 26}, true},
		{Health{Requests: 1000, Customers: 1000, Failing: 4}, false}, {Health{Requests: 1000, Customers: 1000, Failing: 5}, true}} {
		if why := compare(x.now, usual); (why != "") != x.worse {
			t.Errorf("%+v: %q", x.now, why)
		}
	}
}
