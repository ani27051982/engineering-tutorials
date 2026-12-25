// The short real run behind make load-test: routers, cells and map store on
// loopback ports, many clients, live moves back and forth, and a cell that
// is killed in the middle. It checks that no order is lost or doubled and
// that the other cells notice nothing. It never checks speed.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"context"
	"errors"
	"fmt"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/ledger"
	"tutorials/system-design/scalability/cell-based-architecture/internal/shopper"
)

// HTTPConfig sizes the run.
type HTTPConfig struct {
	Customers int
	Clients   int           // per customer
	Time      time.Duration // of traffic
	Moves     int
	Dir       string // for the routers' copies of the map
}

// DefaultHTTPConfig is what make load-test runs.
func DefaultHTTPConfig(dir string) HTTPConfig {
	return HTTPConfig{Customers: 12, Clients: 2, Time: 3 * time.Second, Moves: 8, Dir: dir}
}

// HTTPResult is what the run found.
type HTTPResult struct {
	ledger.Verdict
	Requests     int
	Moves        int  // that went through while the customer kept ordering
	Killed       bool // a cell was killed and came back
	OthersFailed int  // requests of customers in other cells that failed meanwhile
	OwnRefused   int  // requests of its own customers that were refused
	P50, P99     time.Duration
	Took         time.Duration
}

// OK reports whether every check passed.
func (r HTTPResult) OK() bool {
	return r.Verdict.OK() && r.Killed && r.OthersFailed == 0 && r.OwnRefused > 0 && r.Moves > 0
}

// RunHTTP starts the system on real ports, runs the clients and checks.
func RunHTTP(cfg HTTPConfig) HTTPResult {
	p, err := cells.NewPlatform(cells.Config{Cells: 3, Dir: cfg.Dir, Safety: 200 * time.Millisecond, Sweep: 50 * time.Millisecond, MaxSize: 1000,
		// A busy machine must not look like a dead cell, so the timeouts are long.
		Router: cells.RouterConfig{Rate: 1e6, Burst: 1e6, Timeout: 10 * time.Second, Hold: 10 * time.Second, OpenFor: 50 * time.Millisecond},
		Mover:  cells.MoverConfig{Timeout: 10 * time.Second}, Lease: 30 * time.Second})
	check(err)
	defer p.Close()
	p.Run()
	book := ledger.New()
	for _, name := range p.CellNames() {
		book.Watch(name, p.Cell(name).DB)
	}
	network := cells.Loopback()
	var doors []string
	for _, name := range []string{"router-1", "router-2"} {
		url, kill, err := network.Listen("", p.Handler(p.NewRouter(name)))
		check(err)
		defer kill()
		doors = append(doors, url)
	}
	ctx := context.Background()
	names := make([]string, cfg.Customers)
	for i := range names {
		names[i] = fmt.Sprintf("customer-%02d", i)
		_, err := p.Placer.Add(ctx, names[i], 1)
		check(err)
	}

	var res HTTPResult
	var stop atomic.Bool
	var mu sync.Mutex
	var times []time.Duration
	var clients []*shopper.Shopper
	var wg sync.WaitGroup
	start := time.Now()
	for i, name := range names {
		for k := 0; k < cfg.Clients; k++ {
			s := &shopper.Shopper{Customer: name, Login: p.Logins.Issue(name, time.Hour), Base: func() string { return doors[(i+k)%2] },
				Net: network, Clock: cells.RealClock(), Ledger: book, Timeout: 30 * time.Second}
			clients = append(clients, s)
			wg.Add(1)
			go func() {
				defer wg.Done()
				for n := 0; !stop.Load(); n++ {
					took, _ := s.Order(ctx, fmt.Sprintf("c%d-%d", k, n), 100)
					mu.Lock()
					times = append(times, took)
					mu.Unlock()
				}
			}()
		}
	}
	// Live moves of the first customers, next to the traffic.
	for i := 0; i < cfg.Moves; i++ {
		time.Sleep(cfg.Time / time.Duration(4*cfg.Moves))
		e, _ := p.Store.Entry(names[i%3])
		to := fmt.Sprintf("cell-%d", 1+(int(e.Cell[len(e.Cell)-1]-'0'))%3)
		_, err := p.Mover.Move(ctx, names[i%3], to)
		if err != nil && !errors.Is(err, cells.ErrCalledOff) {
			check(err)
		}
		res.Moves += one(err == nil)
	}
	time.Sleep(cfg.Time / 4)
	// One cell dies. Its customers are refused, and send again until it is
	// back. Nobody else may see anything.
	victim := p.Cell("cell-3")
	victim.Kill()
	time.Sleep(cfg.Time / 4)
	res.Killed = !victim.Up()
	victim.Revive(ctx)
	time.Sleep(cfg.Time / 4)
	stop.Store(true)
	wg.Wait()
	res.Took = time.Since(start)
	for _, s := range clients {
		failed := 0
		for _, n := range s.Refused {
			failed += n
		}
		res.Requests += s.Sent
		if e, _ := p.Store.Entry(s.Customer); e.Cell == victim.Name() {
			res.OwnRefused += failed
		} else {
			res.OthersFailed += failed
		}
	}
	for waiting := true; waiting; time.Sleep(10 * time.Millisecond) { // for the workers
		waiting = false
		for _, name := range p.CellNames() {
			waiting = p.Cell(name).DB.Confirm(1000) > 0 || waiting
		}
		waiting = waiting || len(p.Store.Moves()) > 0
	}
	res.Verdict = book.Check(func(customer string) *cells.DB {
		e, _ := p.Store.Entry(customer)
		return p.Cell(e.Cell).DB
	})
	sort.Slice(times, func(i, j int) bool { return times[i] < times[j] })
	res.P50, res.P99 = times[len(times)/2], times[len(times)*99/100]
	return res
}

// String writes the result for the terminal.
func (r HTTPResult) String() string {
	verdict := "PASS"
	if !r.OK() {
		verdict = "FAIL " + strings.Join(r.Notes, "; ")
	}
	return fmt.Sprintf(`orders acknowledged                               %d
lost, doubled, never confirmed, confirmed twice   %d, %d, %d, %d
moments with two owners                           %d
live moves of busy customers                      %d
a cell was killed and came back                   %v
its customers' requests that were refused         %d
failed requests of customers in other cells       %d
speed on this machine (not checked)               %.0f requests/s, p50 %v, p99 %v
%s
`, r.Acked, r.Lost, r.Doubled, r.Unconfirmed, r.Reconfirmed, r.TwoOwners, r.Moves, r.Killed, r.OwnRefused, r.OthersFailed,
		float64(r.Requests)/r.Took.Seconds(), r.P50.Round(10*time.Microsecond), r.P99.Round(10*time.Microsecond), verdict)
}
