// Rider dispatch: which rider picks up which order, and when.
//
// The naive rule (greedy) gives every new order the nearest free rider at
// once. Two things go wrong at dinner time: the nearest rider for this
// order may be the only rider for the next one, and a rider sent the
// moment an order is accepted reaches the restaurant long before a 20
// minute biryani is ready and waits there, idle, while other customers wait
// for a rider.
//
// Batched assignment collects the orders and free riders of a time window
// (30 s here) and solves them together as a minimum-cost assignment
// (the Hungarian algorithm), where the cost of rider r for order o is
//
//	travel(r -> restaurant) + 1 x (minutes r would wait for the food)
//	                        + 2 x (minutes the food would wait for r)
//
// and a pair where the rider would wait more than MaxIdleMin is not
// allowed yet: that order is assigned in a later window, closer to its
// ready time ("just in time"). Food waiting costs more than a rider waiting
// because food gets cold and the customer is the one who leaves.
//
// Order batching (stacking): two orders from the same or adjacent
// restaurants, going to nearby addresses, with ready times close together,
// become one job for one rider when neither customer is delayed more than
// StackMaxExtraMin. At peak this is what stretches a fixed rider fleet.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"math"
	"sort"
	"time"
)

// Dispatch strategies.
const (
	Greedy  = "greedy"
	Batched = "batched"
)

// DispatchConfig tunes dispatch.
type DispatchConfig struct {
	Strategy          string        `json:"strategy"`
	Window            time.Duration `json:"-"`
	WindowSec         float64       `json:"window_s"`
	Stacking          bool          `json:"stacking"`
	MaxPickupKm       float64       `json:"max_pickup_km"`
	MaxIdleMin        float64       `json:"max_idle_minutes"`
	IdleWeight        float64       `json:"idle_weight"`
	FoodWaitWeight    float64       `json:"food_wait_weight"`
	StackMaxExtraMin  float64       `json:"stack_max_extra_minutes"`
	StackRestaurantKm float64       `json:"stack_restaurant_km"`
	StackDropKm       float64       `json:"stack_drop_km"`
	StackReadyGapMin  float64       `json:"stack_ready_gap_minutes"`
	HorizonMin        float64       `json:"horizon_minutes"`    // batched: consider orders ready within this
	MaxJobs           int           `json:"max_jobs_per_round"` // orders in one matrix; a round with more solves several
}

// DefaultDispatch is batched with stacking.
func DefaultDispatch() DispatchConfig {
	return DispatchConfig{Strategy: Batched, Window: 30 * time.Second, WindowSec: 30, Stacking: true, MaxPickupKm: 6,
		MaxIdleMin: 4, IdleWeight: 1, FoodWaitWeight: 2, StackMaxExtraMin: 8, StackRestaurantKm: 0.5,
		StackDropKm: 2, StackReadyGapMin: 5, HorizonMin: 12, MaxJobs: 150}
}

// GreedyDispatch assigns the nearest free rider immediately.
func GreedyDispatch() DispatchConfig {
	d := DefaultDispatch()
	d.Strategy, d.Window, d.WindowSec, d.Stacking, d.HorizonMin = Greedy, 0, 0, false, 0
	return d
}

// Job is what one rider is asked to do: one order, or two stacked orders.
type Job struct {
	ID      string    `json:"id"`
	Orders  []string  `json:"orders"`
	Pick    Point     `json:"pickup"`
	ReadyAt time.Time `json:"ready_at"`
	Drops   []Point   `json:"drops"`
}

// JobInput is an order waiting for a rider.
type JobInput struct {
	OrderID      string
	RestaurantID string
	Pick         Point
	Drop         Point
	ReadyAt      time.Time
}

// FreeRider is a rider available for a job.
type FreeRider struct {
	ID  string
	Loc Point
}

// PairCost is the cost of a rider for a job, and its parts in minutes.
type PairCost struct {
	Cost, TravelMin, IdleMin, FoodWaitMin float64
	OK                                    bool
}

// Cost evaluates rider r for job j at now.
func (d DispatchConfig) Cost(r FreeRider, j Job, now time.Time) PairCost {
	if DistanceKm(r.Loc, j.Pick) > d.MaxPickupKm {
		return PairCost{}
	}
	eta := TravelMinutes(r.Loc, j.Pick)
	readyIn := math.Max(0, j.ReadyAt.Sub(now).Minutes())
	idle := math.Max(0, readyIn-eta)
	wait := math.Max(0, eta-readyIn)
	pc := PairCost{Cost: eta + d.IdleWeight*idle + d.FoodWaitWeight*wait, TravelMin: eta, IdleMin: idle, FoodWaitMin: wait, OK: true}
	if d.Strategy == Batched && idle > d.MaxIdleMin {
		pc.OK = false
	}
	return pc
}

// Stack pairs orders into two-order jobs where that saves rider time and
// delays nobody more than StackMaxExtraMin; the rest become solo jobs.
// Inputs are processed in a deterministic order.
func (d DispatchConfig) Stack(in []JobInput) []Job {
	sort.Slice(in, func(i, j int) bool { return in[i].OrderID < in[j].OrderID })
	solo := func(a JobInput) Job {
		return Job{ID: a.OrderID, Orders: []string{a.OrderID}, Pick: a.Pick, ReadyAt: a.ReadyAt, Drops: []Point{a.Drop}}
	}
	if !d.Stacking {
		out := make([]Job, len(in))
		for i, a := range in {
			out[i] = solo(a)
		}
		return out
	}
	type cand struct {
		i, j   int
		saving float64
		job    Job
	}
	var cands []cand
	for i := range in {
		for j := i + 1; j < len(in); j++ {
			if job, saving, ok := d.pair(in[i], in[j]); ok {
				cands = append(cands, cand{i, j, saving, job})
			}
		}
	}
	sort.SliceStable(cands, func(a, b int) bool { return cands[a].saving > cands[b].saving })
	used := make([]bool, len(in))
	var out []Job
	for _, c := range cands {
		if used[c.i] || used[c.j] {
			continue
		}
		used[c.i], used[c.j] = true, true
		out = append(out, c.job)
	}
	for i, a := range in {
		if !used[i] {
			out = append(out, solo(a))
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

// pair evaluates stacking a and b: pick up at a's restaurant, then b's,
// then drop the nearer customer first.
func (d DispatchConfig) pair(a, b JobInput) (Job, float64, bool) {
	if DistanceKm(a.Pick, b.Pick) > d.StackRestaurantKm || DistanceKm(a.Drop, b.Drop) > d.StackDropKm {
		return Job{}, 0, false
	}
	gap := math.Abs(a.ReadyAt.Sub(b.ReadyAt).Minutes())
	if gap > d.StackReadyGapMin {
		return Job{}, 0, false
	}
	ready := a.ReadyAt
	if b.ReadyAt.After(ready) {
		ready = b.ReadyAt
	}
	// leaving b's restaurant at the later ready time
	leg := TravelMinutes(a.Pick, b.Pick)
	first, second := a, b
	if TravelMinutes(b.Pick, b.Drop) < TravelMinutes(b.Pick, a.Drop) {
		first, second = b, a
	}
	t1 := leg + TravelMinutes(b.Pick, first.Drop)
	t2 := t1 + HandoffMin + TravelMinutes(first.Drop, second.Drop)
	// extra delay = bundled arrival - solo arrival, both measured from the
	// earlier ready time
	base := a.ReadyAt
	if b.ReadyAt.Before(base) {
		base = b.ReadyAt
	}
	wait := ready.Sub(base).Minutes()
	soloArr := func(x JobInput) float64 { return x.ReadyAt.Sub(base).Minutes() + TravelMinutes(x.Pick, x.Drop) }
	extra1 := wait + t1 - soloArr(first)
	extra2 := wait + t2 - soloArr(second)
	if math.Max(extra1, extra2) > d.StackMaxExtraMin {
		return Job{}, 0, false
	}
	saving := TravelMinutes(a.Pick, a.Drop) + TravelMinutes(b.Pick, b.Drop) - t2 + HandoffMin
	if saving <= 0 {
		return Job{}, 0, false
	}
	ids := []string{first.OrderID, second.OrderID} // drop order
	return Job{ID: a.OrderID + "+" + b.OrderID, Orders: ids, Pick: a.Pick, ReadyAt: ready,
		Drops: []Point{first.Drop, second.Drop}}, saving, true
}

// Assignment is one rider given one job.
type Assignment struct {
	Job   Job
	Rider string
	Cost  PairCost
}

// Assign matches jobs to riders: greedy (each job in order takes its
// cheapest free rider) or batched (minimum total cost).
func (d DispatchConfig) Assign(jobs []Job, riders []FreeRider, now time.Time) []Assignment {
	if len(jobs) == 0 || len(riders) == 0 {
		return nil
	}
	costs := make([][]PairCost, len(jobs))
	for i, j := range jobs {
		costs[i] = make([]PairCost, len(riders))
		for k, r := range riders {
			costs[i][k] = d.Cost(r, j, now)
		}
	}
	var out []Assignment
	if d.Strategy == Greedy {
		taken := make([]bool, len(riders))
		for i := range jobs {
			best := -1
			for k := range riders {
				if !taken[k] && costs[i][k].OK && (best < 0 || costs[i][k].TravelMin < costs[i][best].TravelMin) {
					best = k
				}
			}
			if best >= 0 {
				taken[best] = true
				out = append(out, Assignment{Job: jobs[i], Rider: riders[best].ID, Cost: costs[i][best]})
			}
		}
		return out
	}
	m := make([][]float64, len(jobs))
	for i := range jobs {
		m[i] = make([]float64, len(riders))
		for k := range riders {
			if costs[i][k].OK {
				m[i][k] = costs[i][k].Cost
			} else {
				m[i][k] = math.Inf(1)
			}
		}
	}
	for i, k := range MinCostAssignment(m) {
		if k >= 0 {
			out = append(out, Assignment{Job: jobs[i], Rider: riders[k].ID, Cost: costs[i][k]})
		}
	}
	return out
}

// MinCostAssignment solves the rectangular assignment problem with the
// Hungarian algorithm (O(n^2 m)). cost[i][k] = +Inf forbids a pair. It
// returns, for each row, its column or -1.
func MinCostAssignment(cost [][]float64) []int {
	n := len(cost)
	if n == 0 {
		return nil
	}
	m := len(cost[0])
	const forbidden = 1e7
	if n > m {
		t := make([][]float64, m)
		for k := 0; k < m; k++ {
			t[k] = make([]float64, n)
			for i := 0; i < n; i++ {
				t[k][i] = cost[i][k]
			}
		}
		cols := MinCostAssignment(t)
		out := make([]int, n)
		for i := range out {
			out[i] = -1
		}
		for k, i := range cols {
			if i >= 0 {
				out[i] = k
			}
		}
		return out
	}
	a := func(i, j int) float64 {
		v := cost[i-1][j-1]
		if math.IsInf(v, 1) {
			return forbidden
		}
		return v
	}
	inf := math.Inf(1)
	u := make([]float64, n+1)
	v := make([]float64, m+1)
	p := make([]int, m+1)
	way := make([]int, m+1)
	for i := 1; i <= n; i++ {
		p[0] = i
		j0 := 0
		minv := make([]float64, m+1)
		used := make([]bool, m+1)
		for j := range minv {
			minv[j] = inf
		}
		for {
			used[j0] = true
			i0, delta, j1 := p[j0], inf, 0
			for j := 1; j <= m; j++ {
				if !used[j] {
					cur := a(i0, j) - u[i0] - v[j]
					if cur < minv[j] {
						minv[j], way[j] = cur, j0
					}
					if minv[j] < delta {
						delta, j1 = minv[j], j
					}
				}
			}
			for j := 0; j <= m; j++ {
				if used[j] {
					u[p[j]] += delta
					v[j] -= delta
				} else {
					minv[j] -= delta
				}
			}
			j0 = j1
			if p[j0] == 0 {
				break
			}
		}
		for {
			j1 := way[j0]
			p[j0] = p[j1]
			j0 = j1
			if j0 == 0 {
				break
			}
		}
	}
	out := make([]int, n)
	for i := range out {
		out[i] = -1
	}
	for j := 1; j <= m; j++ {
		if p[j] > 0 && !math.IsInf(cost[p[j]-1][j-1], 1) {
			out[p[j]-1] = j - 1
		}
	}
	return out
}
