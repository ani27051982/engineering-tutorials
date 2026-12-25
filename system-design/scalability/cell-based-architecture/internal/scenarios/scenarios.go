// Package scenarios holds the worked examples. cmd/golden writes their
// results to tests/regression/golden, cmd/demo prints them, the README and
// the images show the same numbers, and the regression tests run them again
// and compare.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"math"
	"math/rand/v2"
	"net/http"
	"os"
	"strings"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/ledger"
	"tutorials/system-design/scalability/cell-based-architecture/internal/shopper"
	"tutorials/system-design/scalability/cell-based-architecture/internal/sim"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vnet"
)

// Result is what an example found.
type Result interface {
	// Sections are the tables, as in the README.
	Sections() []Section
	// Wrong lists the claims of the README that do not hold.
	Wrong() []string
}

// Section is a titled piece of text, mostly a Markdown table.
type Section struct{ Title, Text string }

// Names are the golden files, in README order. The last two belong to the
// load test.
var Names = []string{"one_request", "blast_radius", "cell_size", "move", "mover_crash", "release", "map_store_down", "capacity", "day"}

// Run runs one example by name.
func Run(name string) Result {
	return map[string]func() Result{
		"one_request":    func() Result { return RunOneRequest() },
		"blast_radius":   func() Result { return RunBlastRadius() },
		"cell_size":      func() Result { return RunCellSize() },
		"move":           func() Result { return RunMove() },
		"mover_crash":    func() Result { return RunMoverCrash() },
		"release":        func() Result { return RunRelease() },
		"map_store_down": func() Result { return RunMapStoreDown() },
		"capacity":       func() Result { return RunCapacity() },
		"day":            func() Result { return RunDays(sim.DefaultDay()) },
	}[name]()
}

// Report prints a result and returns how many of its claims do not hold.
func Report(w io.Writer, name string, r Result) (failed int) {
	for _, s := range r.Sections() {
		fmt.Fprintf(w, "== %s ==\n\n%s\n", s.Title, s.Text)
	}
	wrong := r.Wrong()
	for _, s := range wrong {
		fmt.Fprintln(w, "FAIL:", s)
	}
	if len(wrong) == 0 {
		fmt.Fprintf(w, "ok: %s\n\n", name)
	}
	return len(wrong)
}

func check(err error) {
	if err != nil {
		panic(err) // the examples have fixed inputs; an error is a bug in them
	}
}

func ms(d time.Duration) float64 { return sim.Round(float64(d.Microseconds())/1000, 1) }

// 1. One request through the router.

// Seen is what reached a cell.
type Seen struct {
	Cell     string `json:"cell"`
	Customer string `json:"customer"`
	Epoch    string `json:"epoch"`
}

// OneCall is one request of the first example.
type OneCall struct {
	What   string `json:"what"`
	Status int    `json:"status"`
	Answer string `json:"answer"`
	Seen   []Seen `json:"reached"` // empty: the router refused it
}

// OneRequest is the first example.
type OneRequest struct {
	Map   map[string]cells.Entry `json:"map"`
	Calls []OneCall              `json:"calls"`
}

// RunOneRequest sends good and bad requests through a router.
func RunOneRequest() OneRequest {
	w := sim.NewWorld(cells.Config{Cells: 2}, time.Millisecond)
	_, door := w.Door("router-1")
	w.SignUp(10, "acme", "globex")
	res := OneRequest{Map: map[string]cells.Entry{}}
	for _, c := range []string{"acme", "globex"} {
		res.Map[c], _ = w.Store.Entry(c)
	}
	var seen []Seen
	var last *http.Request
	direct := false
	w.Net.Judge = func(r *http.Request) vnet.Fault {
		if to := r.Header.Get("X-To"); strings.HasPrefix(to, "cell-") && strings.HasPrefix(r.URL.Path, "/v1/") {
			if last = r; !direct {
				seen = append(seen, Seen{to, r.Header.Get("X-Customer"), r.Header.Get("X-Epoch")})
			}
		}
		return vnet.Fault{}
	}
	send := func(what, url, method, path, body string, header ...string) {
		seen = nil
		req, err := http.NewRequest(method, url+path, strings.NewReader(body))
		check(err)
		for i := 0; i < len(header); i += 2 {
			req.Header.Set(header[i], header[i+1])
		}
		w.Do(func() {
			resp, err := w.Net.RoundTrip(req)
			check(err)
			text, err := io.ReadAll(resp.Body)
			check(err)
			var r cells.Refusal
			check(json.Unmarshal(text, &r))
			answer := strings.TrimSpace(string(text))
			if r.Reason != "" {
				answer = r.Reason
			}
			res.Calls = append(res.Calls, OneCall{what, resp.StatusCode, answer, append([]Seen{}, seen...)})
		})
	}
	const auth, key = "Authorization", "Idempotency-Key"
	acme := "Bearer " + w.Logins.Issue("acme", time.Hour)
	order := `{"item":"paper","cents":1200}`
	send("an order", door, "POST", "/v1/orders", order, auth, acme, key, "k1")
	send("the same order again, same key", door, "POST", "/v1/orders", order, auth, acme, key, "k1")
	send("another order with that key", door, "POST", "/v1/orders", `{"item":"ink","cents":900}`, auth, acme, key, "k1")
	send("a header that claims to be globex", door, "GET", "/v1/total", "", auth, acme, "X-Customer", "globex", "X-Epoch", "1", "X-To", "")
	send("a body that claims to be globex", door, "POST", "/v1/orders", `{"item":"ink","cents":900,"customer":"globex"}`, auth, acme, key, "k2")
	send("a login that has expired", door, "GET", "/v1/total", "", auth, "Bearer "+w.Logins.Issue("acme", -time.Second))
	send("a login with a changed name", door, "GET", "/v1/total", "", auth, "Bearer "+forge(w.Logins.Issue("acme", time.Hour)))
	send("a customer that is not in the map", door, "GET", "/v1/total", "", auth, "Bearer "+w.Logins.Issue("nobody", time.Hour))
	direct = true
	send("straight to a cell, without a router", w.Cell("cell-1").URLs()[0], "GET", "/v1/total", "", "X-Customer", "acme", "X-Epoch", "1")
	send("", door, "GET", "/v1/total", "", auth, acme)
	res.Calls = res.Calls[:len(res.Calls)-1] // this one is only here to be recorded
	var copied []string
	for name := range last.Header {
		copied = append(copied, name, last.Header.Get(name))
	}
	send("a recorded call, sent to the other cell", w.Cell("cell-2").URLs()[0], "GET", "/v1/total", "", copied...)
	w.End()
	return res
}

// forge changes the name in a login token and leaves the signature as it is.
func forge(token string) string {
	parts := strings.Split(token, ".")
	parts[1] = "Z2xvYmV4" + parts[1][min(8, len(parts[1])):]
	return strings.Join(parts, ".")
}

// Wrong checks the claims about the first example.
func (r OneRequest) Wrong() (out []string) {
	want := []int{201, 200, 422, 200, 400, 401, 401, 404, 401, 401}
	for i, c := range r.Calls {
		if c.Status != want[i] {
			out = append(out, fmt.Sprintf("%s: status %d, want %d", c.What, c.Status, want[i]))
		}
		for _, s := range c.Seen {
			if s.Customer != "acme" && i < 9 {
				out = append(out, c.What+": it reached a cell as "+s.Customer)
			}
		}
	}
	return out
}

// 2. The blast radius.

// BlastRow is one incident with one number of cells.
type BlastRow struct {
	Incident string `json:"incident"`
	sim.Blast
}

// BlastRadius is the second example.
type BlastRadius struct {
	Config sim.BlastConfig `json:"-"`
	Rows   []BlastRow      `json:"rows"`
}

// RunBlastRadius plays three incidents against 1, 4 and 10 cells.
func RunBlastRadius() BlastRadius {
	res := BlastRadius{Config: sim.DefaultBlast()}
	for _, x := range []struct {
		name                string
		crash, flood, limit float64
	}{{"a request that crashes its server, sent again twice a second", 2, 0, 0}, {"a customer sends 1,500 requests/s, no limit", 0, 1500, 0},
		{"the same, and the router lets 20/s through", 0, 1500, 20}} {
		for _, n := range []int{1, 4, 10} {
			cfg := res.Config
			cfg.Crash, cfg.Flood, cfg.FloodLimit = x.crash, x.flood, x.limit
			res.Rows = append(res.Rows, BlastRow{x.name, sim.RunBlast(cfg, n)})
		}
	}
	return res
}

// Wrong checks the claims about the blast radius.
func (b BlastRadius) Wrong() (out []string) {
	for i, r := range b.Rows {
		share := 100 / float64(r.Cells)
		switch {
		case i < 6 && (r.CellsHit != 1 || math.Abs(r.HitPct-share) > 1):
			out = append(out, fmt.Sprintf("%d cells: %.1f%% of the customers hit, not about %.0f%%", r.Cells, r.HitPct, share))
		case i >= 6 && r.Hit != 0:
			out = append(out, "the limit did not protect the others")
		}
	}
	return out
}

// 3. How big may a cell be?

// SizeLimit is the largest load within the goal in one situation.
type SizeLimit struct {
	Situation string  `json:"situation"`
	Rate      float64 `json:"largest_rate"`
}

// SizePlan is a whole system built from cells of one size.
type SizePlan struct {
	CellRate float64 `json:"requests_per_second_per_cell"`
	Cells    int     `json:"cells"`
	Servers  int     `json:"servers"`  // in all cells
	Fixed    int     `json:"machines"` // that every cell needs, in all cells
	Total    int     `json:"machines_total"`
	HitPct   float64 `json:"customers_hit_by_one_cell_pct"`
	ExtraPct float64 `json:"more_machines_than_the_largest_pct"`
}

// CellSize is the third example.
type CellSize struct {
	Config sim.SizeConfig  `json:"config"`
	GoalMs float64         `json:"goal_p99_ms"`
	Points []sim.SizePoint `json:"points"`
	Limits []SizeLimit     `json:"limits"`
	Max    float64         `json:"maximum"`
	Total  float64         `json:"plan_for_requests_per_second"`
	Plans  []SizePlan      `json:"plans"`
}

// What the plans assume: a server does perServer requests per second, and
// every cell needs two database machines and one for the queue, the
// balancer and the monitoring.
const (
	perServer = 200.0
	fixed     = 3
)

// RunCellSize loads one cell until it breaks.
func RunCellSize() CellSize {
	res := CellSize{Config: sim.DefaultSize(), GoalMs: 150, Total: 6000}
	for _, rate := range []float64{200, 400, 600, 700, 800, 900, 1000} {
		res.Points = append(res.Points, sim.LoadCell(res.Config, rate))
	}
	lost, moving, both := res.Config, res.Config, res.Config
	lost.Servers, both.Servers = lost.Servers-1, both.Servers-1
	moving.MovePerSec, both.MovePerSec = 20, 20
	for _, x := range []struct {
		name string
		cfg  sim.SizeConfig
	}{{"all is well", res.Config}, {"one of the 4 servers is down", lost}, {"a customer is being copied out", moving}, {"both", both}} {
		res.Limits = append(res.Limits, SizeLimit{x.name, sim.LargestLoad(x.cfg, res.GoalMs, 10)})
	}
	res.Max = math.Floor(res.Limits[3].Rate/50) * 50
	for _, size := range []float64{res.Max, res.Max / 2, res.Max / 4, res.Max / 8} {
		n := int(math.Ceil(res.Total / size))
		servers := n * (int(math.Ceil(res.Total/float64(n)/perServer)) + 1)
		res.Plans = append(res.Plans, SizePlan{CellRate: sim.Round(size, 0), Cells: n, Servers: servers, Fixed: n * fixed, Total: servers + n*fixed,
			HitPct: sim.Round(100/float64(n), 1)})
	}
	for i := range res.Plans {
		res.Plans[i].ExtraPct = sim.Round(100*float64(res.Plans[i].Total)/float64(res.Plans[0].Total)-100, 0)
	}
	return res
}

// Wrong checks the claims about the cell size.
func (c CellSize) Wrong() (out []string) {
	last := c.Points[len(c.Points)-1]
	best := 0.0
	for _, p := range c.Points {
		best = math.Max(best, p.Done)
	}
	if last.Done > best/2 {
		out = append(out, "an overloaded cell does not collapse")
	}
	if c.Limits[3].Rate >= c.Limits[0].Rate || c.Max > c.Limits[3].Rate {
		out = append(out, "there is no reserve")
	}
	return out
}

// 4. Moving a busy customer.

// Moment is one line in the timeline of a move.
type Moment struct {
	AtMs   float64 `json:"at_ms"`
	What   string  `json:"what"`
	Acked  int     `json:"orders_acknowledged"`
	Copied int     `json:"rows_copied"`
	Gap    int     `json:"gap"` // changes that the target did not have yet
}

// MoveWay is one way of moving.
type MoveWay struct {
	Way     string  `json:"way"`
	PauseMs float64 `json:"pause_ms"`
	ledger.Verdict
}

// MoveExample is the fourth example.
type MoveExample struct {
	Rows       int       `json:"orders_before"`
	OrdersPerS float64   `json:"orders_per_second"`
	Timeline   []Moment  `json:"timeline"`
	PauseMs    float64   `json:"pause_ms"`
	UsualMs    float64   `json:"slowest_order_before_ms"`
	SlowestMs  float64   `json:"slowest_order_during_ms"`
	NeighborMs float64   `json:"slowest_order_of_the_neighbour_ms"`
	Refused    int       `json:"refused"`
	Ways       []MoveWay `json:"ways"`
}

const busyRows = 10_000

// moveOnce moves a busy customer and returns what happened to the orders.
func moveOnce(unsafe cells.Unsafe) (res MoveExample, way MoveWay) {
	w := sim.NewWorld(cells.Config{Cells: 2, MaxSize: 1000, Work: 20 * time.Millisecond, Safety: 5 * time.Second,
		Router: cells.RouterConfig{Rate: 1e5, Burst: 1e5, Poll: time.Second}}, time.Millisecond)
	w.Net.PerKB = 20 * time.Microsecond
	_, door := w.Door("router-1")
	_, other := w.Door("router-2") // it learns about the switch when it asks next, or from a cell
	w.SignUp(300, "acme")
	w.SignUp(400, "filler") // so that the next one lands next to acme
	w.SignUp(1, "neighbour")
	home := w.Owner("acme")
	for i := 0; i < busyRows; i++ {
		key := fmt.Sprintf("old-%d", i)
		o, _, err := home.Create(cells.Call{Customer: "acme", Epoch: 1}, key, key, 100)
		check(err)
		w.Ledger.Acked("acme", key, o.ID)
	}
	for home.Confirm(1000) > 0 {
	}
	rnd := rand.New(rand.NewPCG(4, 4))
	// Now and then the answer to a client gets lost, and the client sends the
	// order again with the same key.
	w.Net.Judge = func(r *http.Request) vnet.Fault {
		return vnet.Fault{LoseAnswer: r.Header.Get("X-To") == "" && r.Method == http.MethodPost && rnd.IntN(100) < 3}
	}
	const writers = 12
	stop, acked, from, to := false, 0, time.Duration(0), time.Duration(0)
	slow := map[string]*time.Duration{"before": new(time.Duration), "during": new(time.Duration), "neighbour": new(time.Duration)}
	write := func(customer, base string, n int) {
		w.Clock.Go(func() {
			s := w.Shopper(customer, base)
			s.Timeout = 300 * time.Millisecond
			for i := 0; !stop; i++ {
				began, sent := w.Clock.Since(), s.Sent
				took, _ := s.Order(w.Ctx, fmt.Sprintf("w%d-%d", n, i), 100)
				if customer == "acme" {
					acked++
				}
				if s.Sent == sent+1 { // the others wait for a lost answer, not for the move
					kind := "before"
					switch {
					case customer == "neighbour":
						kind = "neighbour"
					case from > 0 && (to == 0 || began <= to):
						kind = "during"
					}
					*slow[kind] = max(*slow[kind], took)
				}
				check(w.Clock.Sleep(w.Ctx, time.Duration(4+rnd.IntN(4))*time.Millisecond))
			}
			res.Refused += s.Refused["paused"] + s.Refused["cell_unavailable"]
		})
	}
	for i := 0; i < writers; i++ {
		write("acme", []string{door, other}[i%2], i)
	}
	write("neighbour", door, writers)
	w.Clock.RunFor(time.Second)
	res.Rows, res.OrdersPerS = busyRows, float64(acked)
	start, began := acked, w.Clock.Since()
	note := func(what string, p cells.Progress) {
		res.Timeline = append(res.Timeline, Moment{ms(w.Clock.Since() - began), what, acked - start, p.Copied, p.Gap})
	}
	mover := w.NewMover("mover-2", cells.MoverConfig{Unsafe: unsafe, Hook: func(p cells.Progress) error {
		switch {
		case p.Call == "stage":
			note("1. copy: the target is ready", p)
		case p.Call == "advance" && p.Move.State == cells.Following:
			note("2. follow: the snapshot is there", p)
		case p.Call == "changes" && p.Move.State == cells.Following:
			note("2. follow: next piece of the log", p)
		case p.Call == "fence" && from == 0:
			from = w.Clock.Since()
			note("3. switch: the source is fenced", p)
		case p.Call == "switch":
			note("3. switch: the map has changed", p)
		case p.Call == "activate":
			to = w.Clock.Since()
			note("3. switch: the target is open", p)
		case p.Call == "leave":
			note("4. clean: the source forwards", p)
		}
		return nil
	}})
	w.Do(func() {
		_, err := mover.Move(w.Ctx, "acme", "cell-2")
		check(err)
	})
	w.Run()
	w.Clock.RunFor(3 * time.Second)
	stop = true
	if !unsafe.SkipFence {
		res.PauseMs = ms(to - from)
	}
	res.UsualMs, res.SlowestMs, res.NeighborMs = ms(*slow["before"]), ms(*slow["during"]), ms(*slow["neighbour"])
	verdict := w.Verdict()
	verdict.Notes = nil
	return res, MoveWay{PauseMs: res.PauseMs, Verdict: verdict}
}

// RunMove moves the customer in four steps, and then in four wrong ways.
func RunMove() MoveExample {
	var res MoveExample
	for _, x := range []struct {
		name   string
		unsafe cells.Unsafe
	}{{"four steps", cells.Unsafe{}}, {"copy, then switch", cells.Unsafe{SkipLog: true}},
		{"no fence", cells.Unsafe{SkipFence: true, Overlap: time.Second}},
		{"keys left behind", cells.Unsafe{LeaveKeys: true}}, {"queue left behind", cells.Unsafe{LeaveQueue: true}}} {
		one, way := moveOnce(x.unsafe)
		if x.unsafe == (cells.Unsafe{}) {
			res = one
		}
		way.Way = x.name
		res.Ways = append(res.Ways, way)
	}
	return res
}

// Wrong checks the claims about the ways to move.
func (m MoveExample) Wrong() (out []string) {
	if !m.Ways[0].OK() || m.Refused != 0 {
		out = append(out, fmt.Sprintf("the four steps: %+v, %d refused", m.Ways[0], m.Refused))
	}
	if m.Ways[1].Lost == 0 || m.Ways[2].Lost == 0 || m.Ways[2].TwoOwners == 0 || m.Ways[3].Doubled == 0 || m.Ways[4].Unconfirmed == 0 {
		out = append(out, "a wrong way did no harm")
	}
	if m.NeighborMs > m.UsualMs {
		out = append(out, "the neighbour felt the move")
	}
	return out
}

// 5. The mover dies.

// CrashRow is a move whose mover died right after one call.
type CrashRow struct {
	State   string  `json:"journal"`
	Call    string  `json:"died_after"`
	Outcome string  `json:"outcome"`
	Cell    string  `json:"customer_is_in"`
	PauseMs float64 `json:"pause_ms"`
	Lost    int     `json:"lost"`
	Doubled int     `json:"doubled"`
	Refused int     `json:"refused"`
	OK      bool    `json:"-"`
}

// MoverCrash is the fifth example.
type MoverCrash struct {
	LeaseMs float64    `json:"lease_ms"`
	Rows    []CrashRow `json:"rows"`
}

var errPower = errors.New("the mover lost its power")

// crashAfter moves a customer with a mover that dies after its n-th call.
// more is false if the move had fewer calls.
func crashAfter(n int) (row CrashRow, more bool) {
	w := sim.NewWorld(cells.Config{Cells: 2, Lease: time.Second, Sweep: 100 * time.Millisecond, Safety: time.Second,
		Mover:  cells.MoverConfig{Page: 100, Timeout: 200 * time.Millisecond},
		Router: cells.RouterConfig{Rate: 1e5, Burst: 1e5}}, time.Millisecond)
	_, door := w.Door("router-1")
	w.SignUp(10, "acme")
	stop := false
	var slowest time.Duration
	var sent []*shopper.Shopper
	for i := 0; i < 3; i++ {
		s := w.Shopper("acme", door)
		sent = append(sent, s)
		w.Clock.Go(func() {
			for k := 0; !stop; k++ {
				took, _ := s.Order(w.Ctx, fmt.Sprintf("w%d-%d", i, k), 100)
				slowest = max(slowest, took)
				check(w.Clock.Sleep(w.Ctx, 10*time.Millisecond))
			}
		})
	}
	w.Clock.RunFor(500 * time.Millisecond)
	slowest = 0
	mover := w.NewMover("mover-that-dies", cells.MoverConfig{Page: 100, Gap: 5, Hook: func(p cells.Progress) error {
		n--
		if n != 0 {
			return nil
		}
		row.State, row.Call, more = string(p.Move.State), p.Call+" in the map store", true
		if p.Cell != "" {
			row.Call = p.Call + " in " + p.Cell
		}
		if p.Move.State == cells.Cleaning && p.Call == "drop" {
			return nil // cannot happen here: the sweeper deletes
		}
		return errPower
	}})
	w.Do(func() { _, _ = mover.Move(w.Ctx, "acme", "cell-2") }) // the journal has the result
	w.Run()                                                     // another mover looks for abandoned moves
	w.Clock.RunFor(4 * time.Second)
	stop = true
	w.Clock.RunFor(time.Second)
	m, err := w.Store.Move(1)
	check(err)
	e, _ := w.Store.Entry("acme")
	row.Cell, row.PauseMs = e.Cell, ms(slowest)
	row.Outcome = map[cells.MoveState]string{cells.Done: "went on", cells.Aborted: "called off"}[m.State]
	for _, s := range sent {
		for _, k := range s.Refused {
			row.Refused += k
		}
	}
	v := w.Verdict()
	row.Lost, row.Doubled, row.OK = v.Lost, v.Doubled, v.OK()
	return row, more
}

// RunMoverCrash lets the mover die after every single call of a move.
func RunMoverCrash() MoverCrash {
	res := MoverCrash{LeaseMs: 1000}
	for n := 1; ; n++ {
		row, more := crashAfter(n)
		if !more {
			return res
		}
		res.Rows = append(res.Rows, row)
	}
}

// Wrong checks the claims about dying movers.
func (m MoverCrash) Wrong() (out []string) {
	for _, r := range m.Rows {
		home := map[string]string{"went on": "cell-2", "called off": "cell-1"}[r.Outcome]
		if !r.OK || r.Cell != home || r.Refused > 0 {
			out = append(out, fmt.Sprintf("died after %s: %+v", r.Call, r))
		}
	}
	return out
}

// 6. Releases.

// BakeRow is one length of the bake time.
type BakeRow struct {
	BakeMin   float64 `json:"bake_minutes"`
	GoodHours float64 `json:"good_release_hours"`
	LateHit   float64 `json:"late_failure_customers_hit_pct"`
	ClockHave int     `json:"clock_failure_cells_that_have_it"`
	ClockHit  float64 `json:"clock_failure_customers_hit_pct"`
}

// ReleaseExample is the sixth example.
type ReleaseExample struct {
	Rows  []sim.Rollout `json:"rows"`
	Bakes []BakeRow     `json:"bake_times_10_cells"`
}

// RunRelease brings out three bad releases, all at once and cell by cell.
func RunRelease() ReleaseExample {
	var res ReleaseExample
	late := sim.ReleaseCase{Name: "fails after 20 minutes", FailPct: 20, After: 20 * time.Minute}
	const bake = 30 * time.Minute
	for _, c := range []sim.ReleaseCase{{Name: "fails at once", FailPct: 20}, late, {Name: "fails for 5 customers", FailPct: 100, Customers: 5}} {
		for _, n := range []int{1, 4, 10} {
			res.Rows = append(res.Rows, sim.RunRollout(c, n, true, bake, 1))
			if n > 1 {
				res.Rows = append(res.Rows, sim.RunRollout(c, n, false, bake, 1))
			}
		}
	}
	// A bug that waits for a time of day shows in every cell that has the
	// release by then.
	clock := sim.ReleaseCase{Name: "fails at a time of day", FailPct: 20, At: 22 * time.Minute}
	for _, b := range []time.Duration{5 * time.Minute, 10 * time.Minute, 30 * time.Minute, 60 * time.Minute} {
		good, slow, noon := sim.RunRollout(sim.ReleaseCase{Name: "good"}, 10, false, b, 1), sim.RunRollout(late, 10, false, b, 1), sim.RunRollout(clock, 10, false, b, 1)
		res.Bakes = append(res.Bakes, BakeRow{b.Minutes(), good.DoneH, slow.HitPct, noon.CellsWith, noon.HitPct})
	}
	return res
}

// Wrong checks the claims about releases.
func (r ReleaseExample) Wrong() (out []string) {
	for _, x := range r.Rows {
		if x.FoundMin < 0 || (x.How == "cell by cell" && x.CellsWith != 1) {
			out = append(out, fmt.Sprintf("%s, %d cells: %+v", x.Release, x.Cells, x))
		}
	}
	for _, b := range r.Bakes {
		if b.GoodHours == 0 {
			out = append(out, "a good release was taken back")
		}
	}
	return out
}

// 7. The map store is gone.

// Watch7 is one line of the diary.
type Watch7 struct {
	Minute  int    `json:"minute"`
	Event   string `json:"event"`
	Orders  int    `json:"orders_ok"` // since the last line
	Refused int    `json:"refused"`
	Version uint64 `json:"map_version_of_router_1"`
	Source  string `json:"map_came_from"`
	Note    string `json:"result"`
}

// MapStoreDown is the seventh example.
type MapStoreDown struct {
	Rows []Watch7 `json:"rows"`
}

// RunMapStoreDown takes the map store away for an hour.
func RunMapStoreDown() MapStoreDown {
	dir, err := os.MkdirTemp("", "cells-*")
	check(err)
	defer os.RemoveAll(dir)
	w := sim.NewWorld(cells.Config{Cells: 2, Dir: dir, Work: 250 * time.Millisecond, Sweep: 5 * time.Second,
		Router: cells.RouterConfig{Poll: 5 * time.Second}}, time.Millisecond)
	w.Run()
	router, door := w.Door("router-1")
	// Router 2 looks for a new map once and then hears nothing any more: the
	// oldest map that a router can have.
	_, old := w.Door("router-2")
	var customers []string
	for i := 1; i <= 20; i++ {
		customers = append(customers, fmt.Sprintf("customer-%02d", i))
	}
	w.SignUp(1, customers...)
	w.Clock.RunFor(6 * time.Second)
	begin := w.Clock.Since()

	stop := false
	var clients []*shopper.Shopper
	orders, refused := 0, 0
	for _, c := range customers {
		s := w.Shopper(c, "")
		s.Base = func() string { return door }
		clients = append(clients, s)
		w.Clock.Go(func() {
			for i := 0; !stop; i++ {
				if _, ok := s.Order(w.Ctx, fmt.Sprintf("order-%d", i), 100); ok {
					orders++
				}
				check(w.Clock.Sleep(w.Ctx, 2*time.Second))
			}
		})
	}
	var res MapStoreDown
	ordersBefore := 0
	line := func(event, note string) {
		now := 0
		for _, s := range clients {
			for _, n := range s.Refused {
				now += n
			}
		}
		st := router.Maps.Status()
		res.Rows = append(res.Rows, Watch7{int((w.Clock.Since() - begin).Round(time.Minute).Minutes()), event, orders - ordersBefore, now - refused, st.Version, st.Source, note})
		ordersBefore, refused = orders, now
	}
	reason := func(err error) string {
		if err == nil {
			return "works"
		}
		return "waits: " + cells.ReasonOf(err).Reason
	}
	signUp := func(name string) (e cells.Entry, err error) {
		w.Do(func() { e, err = w.Placer.Add(w.Ctx, name, 1) })
		return e, err
	}
	move := func(customer, to string) (err error) {
		w.Do(func() { _, err = w.Mover.Move(w.Ctx, customer, to) })
		return err
	}
	w.Clock.RunFor(10 * time.Minute)
	line("all is well", "")
	w.StopStore()
	w.Clock.RunFor(20 * time.Minute)
	line("the map store has been away for 20 minutes", "")
	_, err = signUp("newcomer")
	line("a new customer signs up", reason(err))
	line("a customer is to be moved", reason(move("customer-01", "cell-2")))
	router, door = w.Door("router-1")
	w.Clock.RunFor(40 * time.Minute)
	line("router 1 was restarted, 40 minutes more", "serves from its copy on disk")
	check(w.StartStore())
	w.Clock.RunFor(10 * time.Second)
	_, err = signUp("newcomer")
	line("the map store is back; the sign-up again", reason(err))
	line("the move again", reason(move("customer-01", "cell-2")))
	w.StopStore()
	first := w.Shopper("customer-01", old)
	w.Do(func() {
		_, status := first.Total(w.Ctx)
		line("store away again; a router asks with a map from before the move", fmt.Sprintf("status %d, the old cell said where", status))
	})
	check(w.StartStore())
	w.Clock.RunFor(10 * time.Minute)
	stop = true
	w.Clock.RunFor(5 * time.Second)
	v := w.Verdict()
	line("ten minutes later", fmt.Sprintf("%d orders lost, %d doubled", v.Lost, v.Doubled))
	return res
}

// Wrong checks the claims about life without the map store.
func (m MapStoreDown) Wrong() (out []string) {
	for _, r := range m.Rows {
		if r.Refused != 0 {
			out = append(out, fmt.Sprintf("minute %d: %d orders refused", r.Minute, r.Refused))
		}
	}
	if !strings.HasPrefix(m.Rows[2].Note, "waits") || m.Rows[5].Note != "works" || !strings.HasPrefix(m.Rows[7].Note, "status 200") {
		out = append(out, fmt.Sprintf("%+v", m.Rows))
	}
	return out
}

// 8. The capacity plan.

// Plan is one level of the capacity plan.
type Plan struct {
	Level     string  `json:"level"`
	Customers int     `json:"customers"`
	Rate      float64 `json:"peak_requests_per_second"`
	Cells     int     `json:"cells"`
	Servers   int     `json:"servers_in_cells"`
	Machines  int     `json:"other_machines_in_cells"`
	Routers   int     `json:"routers"`
	MapMB     float64 `json:"map_mb"`
	HitPct    float64 `json:"customers_hit_by_one_cell_pct"`
	ReleaseH  float64 `json:"hours_for_a_release"`
}

// Capacity is the capacity plan.
type Capacity struct {
	CellRate float64 `json:"cell_requests_per_second"`
	Plans    []Plan  `json:"plans"`
}

// RunCapacity plans for 1x, 10x and 100x. A cell stays as it is; the number
// of cells grows.
func RunCapacity() Capacity {
	const (
		cellRate  = 600.0  // below the tested maximum of example 3
		perRouter = 5000.0 // requests per second, at 60% load
		entry     = 60.0   // bytes per customer in the map
	)
	res := Capacity{CellRate: cellRate}
	for _, x := range []struct {
		level     string
		customers int
		rate      float64
	}{{"1x", 10_000, 2_400}, {"10x", 100_000, 24_000}, {"100x", 1_000_000, 240_000}} {
		n := int(math.Ceil(x.rate / cellRate))
		waves := 2 // 1, 1, 2, 4, ... cells, half an hour each
		for left, size := n-2, 2; left > 0; size *= 2 {
			left -= size
			waves++
		}
		res.Plans = append(res.Plans, Plan{Level: x.level, Customers: x.customers, Rate: x.rate, Cells: n,
			Servers: n * (int(math.Ceil(cellRate/perServer)) + 1), Machines: n * fixed, Routers: int(math.Ceil(x.rate/perRouter)) + 2,
			MapMB: sim.Round(float64(x.customers)*entry/1e6, 1), HitPct: sim.Round(100/float64(n), 2), ReleaseH: float64(waves) / 2})
	}
	return res
}

// Wrong checks the plan.
func (c Capacity) Wrong() (out []string) {
	for _, p := range c.Plans {
		if float64(p.Cells)*c.CellRate < p.Rate {
			out = append(out, p.Level+": too few cells")
		}
	}
	return out
}

// 9. The day of the load test.

// Days is the load simulation.
type Days struct {
	Config sim.DayConfig `json:"config"`
	Rows   []sim.Day     `json:"rows"`
}

// RunDays plays the same day against 1, 4 and 10 cells.
func RunDays(cfg sim.DayConfig) Days {
	res := Days{Config: cfg}
	for _, n := range []int{1, 4, 10} {
		res.Rows = append(res.Rows, sim.RunDay(cfg, n))
	}
	return res
}

// Wrong checks the claims about the day.
func (d Days) Wrong() (out []string) {
	a, b, c := d.Rows[0], d.Rows[1], d.Rows[2]
	if !(a.Hit > b.Hit && b.Hit > c.Hit && a.Failed > b.Failed && b.Failed > c.Failed && a.Servers < b.Servers && b.Servers < c.Servers) {
		out = append(out, "more cells did not mean fewer failures and more servers")
	}
	return out
}
