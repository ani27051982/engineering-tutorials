// Tests of the simulations: the queues against what theory says, and the
// property test's power to find the bugs that it is there for.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"math"
	"math/rand/v2"
	"testing"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
)

func near(t *testing.T, what string, got, want, tolerance float64) {
	t.Helper()
	if math.Abs(got-want) > tolerance*want {
		t.Errorf("%s: %.4f, want %.4f", what, got, want)
	}
}

// One server at half load: the mean time in the system is service/(1-0.5).
func TestPoolAgainstTheory(t *testing.T) {
	r := rand.New(rand.NewPCG(1, 1))
	p, now, sum, n := newPool(1, 1), 0.0, 0.0, 200_000
	for i := 0; i < n; i++ {
		now += r.ExpFloat64() * 2
		took, ok := p.arrive(now, r.ExpFloat64(), 1e9, 0)
		if !ok {
			t.Fatal("refused")
		}
		sum += took
	}
	near(t, "M/M/1 at 50%", sum/float64(n), 2, 0.03)
}

func TestPoolCrash(t *testing.T) {
	p := newPool(2, 2)
	for i := 0; i < 5; i++ {
		p.arrive(0, 2.5, 100, i) // the last one waits for slot 0
	}
	broken, hit := p.crash(1, 30)
	if !hit || p.crashes != 1 || len(broken) != 3 { // slots 0 and 1, with the one that waited
		t.Fatalf("%v %v", broken, hit)
	}
	if took, ok := p.arrive(2, 1, 5, 9); !ok || took != 1.5 {
		t.Errorf("the other server: %v %v", took, ok)
	}
	if broken, hit = p.crash(3, 30); !hit || len(broken) != 1 {
		t.Errorf("the job that is still running breaks: %v %v", broken, hit)
	}
	if took, ok := p.arrive(4, 1, 5, 9); ok || took != 5 {
		t.Errorf("nobody is free for a while: %v %v", took, ok)
	}
	if _, hit = p.crash(5, 30); hit {
		t.Error("a request that finds no server cannot crash one")
	}
}

func TestHistogramAndDigits(t *testing.T) {
	var h histogram
	for i := 1; i <= 1000; i++ {
		h.add(float64(i)/1000, 1)
	}
	near(t, "p50", h.percentile(50), 500, 0.03)
	near(t, "p99", h.percentile(99), 990, 0.03)
	h.add(1, -1)
	if h.n != 999 {
		t.Error("not taken out")
	}
	if (&histogram{}).percentile(50) != 0 {
		t.Error("an empty histogram")
	}
	if digits(0, 3) != 0 || digits(1234.5, 3) != 1230 || digits(0.012345, 3) != 0.0123 || Round(1.25, 1) != 1.3 {
		t.Error("rounding")
	}
}

func TestCrowd(t *testing.T) {
	c, r := newCrowd(100), rand.New(rand.NewPCG(2, 2))
	got, sum := make([]float64, 100), 0.0
	for i := 0; i < 200_000; i++ {
		got[c.pick(r)] += 1.0 / 200_000
	}
	for i := range got {
		sum += c.share[i]
		near(t, "share", got[i], c.share[i], 0.15)
	}
	near(t, "all shares", sum, 1, 1e-9)
	cellOf, load := c.assign(4)
	near(t, "fullest cell", math.Max(math.Max(load[0], load[1]), math.Max(load[2], load[3])), 0.25, 0.02)
	if len(cellOf) != 100 {
		t.Error("somebody has no cell")
	}
}

func TestQuietDayInOneCell(t *testing.T) {
	calm := DefaultBlast()
	calm.Seconds, calm.From, calm.To = 60, 10, 50
	if b := RunBlast(calm, 4); b.Failed != 0 || b.Hit != 0 || b.CellsHit != 0 {
		t.Errorf("%+v", b)
	}
}

func TestLoadCellAlone(t *testing.T) {
	// Without contention and far from any limit, a request takes what its
	// parts take: 25 + 6 + 0.8 ms on average, so a median of about 23 ms.
	p := LoadCell(DefaultSize(), 20)
	if p.P50 < 18 || p.P50 > 32 || p.FailedPct != 0 {
		t.Errorf("%+v", p)
	}
	if got := LargestLoad(DefaultSize(), 1, 10); got != 0 {
		t.Errorf("a goal that no load can meet: %v", got)
	}
}

func TestChaosHoldsWithoutTheShortcutsAndFailsWithThem(t *testing.T) {
	good := Chaos(ChaosConfig{Seed: 1, Customers: 4, Time: 5 * time.Second, Dir: t.TempDir()})
	if !good.OK() || good.Open != 0 || good.StaleReads != 0 || good.Acked < 50 || good.Moves == 0 {
		t.Errorf("%+v", good)
	}
	for name, u := range map[string]cells.Unsafe{"no fence": {SkipFence: true, Overlap: 300 * time.Millisecond}, "backup": {SkipLog: true},
		"no keys": {LeaveKeys: true}, "no queue": {LeaveQueue: true}} {
		found := false
		for seed := uint64(1); seed <= 8 && !found; seed++ {
			r := Chaos(ChaosConfig{Seed: seed, Customers: 4, Time: 5 * time.Second, Dir: t.TempDir(), Unsafe: u})
			found = !r.OK() || r.StaleReads > 0
		}
		if !found {
			t.Errorf("%s: the property test does not notice", name)
		}
	}
}

func TestRealRun(t *testing.T) {
	cfg := DefaultHTTPConfig(t.TempDir())
	cfg.Customers, cfg.Time, cfg.Moves = 6, 800*time.Millisecond, 3
	r := RunHTTP(cfg)
	if !r.OK() {
		t.Errorf("%s", r)
	}
}

func TestCheckStopsTheProgram(t *testing.T) {
	defer func() {
		if recover() == nil {
			t.Error("an error was ignored")
		}
	}()
	check(cells.ErrFull)
}
