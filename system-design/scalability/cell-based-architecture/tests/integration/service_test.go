//go:build integration

// The running system over real HTTP while things break: the map store goes
// away, also across a restart of a router; movers die at every step; a cell
// is killed; a release fails.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/ledger"
	"tutorials/system-design/scalability/cell-based-architecture/internal/shopper"
)

var ctx = context.Background()

// service is the running platform with a ledger that watches it.
type service struct {
	*cells.Platform
	t      *testing.T
	ledger *ledger.Ledger
	net    cells.Network
	wg     sync.WaitGroup
	stop   atomic.Bool
	pause  time.Duration // of a customer between two orders
}

func start(t *testing.T, cfg cells.Config) *service {
	t.Helper()
	// A busy machine must not look like a dead cell.
	cfg.Router.Timeout, cfg.Router.Rate, cfg.Router.Burst = 10*time.Second, 1e6, 1e6
	if cfg.Router.OpenFor == 0 {
		cfg.Router.OpenFor = 20 * time.Millisecond
	}
	p, err := cells.NewPlatform(cfg)
	if err != nil {
		t.Fatal(err)
	}
	s := &service{Platform: p, t: t, ledger: ledger.New(), net: cells.Loopback(), pause: time.Millisecond}
	for _, name := range p.CellNames() {
		s.ledger.Watch(name, p.Cell(name).DB)
	}
	t.Cleanup(func() { s.stop.Store(true); s.wg.Wait(); p.Close() })
	return s
}

// router starts a router on a port of its own.
func (s *service) router(name string) (*cells.Router, *httptest.Server) {
	r := s.NewRouter(name)
	front := httptest.NewServer(s.Handler(r))
	s.t.Cleanup(front.Close)
	return r, front
}

func (s *service) add(names ...string) {
	s.t.Helper()
	for _, c := range names {
		if _, err := s.Placer.Add(ctx, c, 1); err != nil {
			s.t.Fatal(err)
		}
	}
}

func (s *service) shopper(customer string, doors ...string) *shopper.Shopper {
	n := 0
	return &shopper.Shopper{Customer: customer, Login: s.Logins.Issue(customer, time.Hour), Net: s.net, Clock: cells.RealClock(), Ledger: s.ledger, Timeout: 30 * time.Second,
		Base: func() string { n++; return doors[n%len(doors)] }}
}

// buy lets a customer place one order after the other until s.stop is set.
func (s *service) buy(customer string, doors ...string) *shopper.Shopper {
	c := s.shopper(customer, doors...)
	s.wg.Add(1)
	go func() {
		defer s.wg.Done()
		for i := 0; !s.stop.Load(); i++ {
			c.Order(ctx, fmt.Sprintf("o%d", i), 100)
			time.Sleep(s.pause)
		}
	}()
	return c
}

func eventually(t *testing.T, what string, ok func() bool) {
	t.Helper()
	for end := time.Now().Add(30 * time.Second); !ok(); time.Sleep(2 * time.Millisecond) {
		if time.Now().After(end) {
			t.Fatalf("still not: %s", what)
		}
	}
}

// verdict waits for the workers and asks the ledger.
func (s *service) verdict() {
	s.t.Helper()
	eventually(s.t, "every order is confirmed and no move is open", func() bool {
		waiting := len(s.Store.Moves())
		for _, name := range s.CellNames() {
			waiting += s.Cell(name).DB.Confirm(100)
		}
		return waiting == 0
	})
	v := s.ledger.Check(func(customer string) *cells.DB {
		e, _ := s.Store.Entry(customer)
		return s.Cell(e.Cell).DB
	})
	if !v.OK() || v.Acked == 0 {
		s.t.Errorf("%+v", v)
	}
}

func (s *service) refused(c *shopper.Shopper) (n int) {
	for _, k := range c.Refused {
		n += k
	}
	return n
}

// FAILURE TEST from the design: the map store is taken away. Routers go on,
// one of them is restarted and starts from its copy on disk, and what needs
// the store waits and works again afterwards.
func TestMapStoreTakenAway(t *testing.T) {
	dir := t.TempDir()
	s := start(t, cells.Config{Cells: 3, Dir: dir, Router: cells.RouterConfig{Poll: 10 * time.Millisecond}})
	s.add("acme", "globex", "initech")
	r1, front1 := s.router("router-1")
	eventually(t, "router 1 has the map", func() bool { return r1.Maps.Status().Customers == 3 })
	eventually(t, "and its copy", func() bool { return len(glob(t, dir, "router-1.map")) == 1 })
	s.StopStore()

	place := func(front *httptest.Server, key string) {
		t.Helper()
		for _, c := range []string{"acme", "globex", "initech"} {
			x := s.shopper(c, front.URL)
			if _, ok := x.Order(ctx, key, 5); !ok || s.refused(x) != 0 {
				t.Errorf("%s: %v", c, x.Refused)
			}
		}
	}
	place(front1, "without-the-store")
	front1.Close()
	again, front2 := s.router("router-1") // the restart
	if st := again.Maps.Status(); st.Source != "disk" || st.Customers != 3 {
		t.Fatalf("%+v", st)
	}
	place(front2, "after-a-restart")
	if _, err := s.Placer.Add(ctx, "newcomer", 1); !errors.Is(err, cells.ErrUnreachable) {
		t.Errorf("a sign-up without the store: %v", err)
	}
	if _, err := s.Mover.Move(ctx, "acme", "cell-2"); !errors.Is(err, cells.ErrUnreachable) {
		t.Errorf("a move without the store: %v", err)
	}
	// A router without a copy has nothing to go by, and says so.
	_, front3 := s.router("router-new")
	x := s.shopper("acme", front3.URL)
	if a := x.Do(ctx, http.MethodGet, "/v1/total", "", ""); a.Status != 503 || a.Reason() != "no_map" {
		t.Errorf("%d %s", a.Status, a.Body)
	}
	if err := s.StartStore(); err != nil {
		t.Fatal(err)
	}
	s.add("newcomer")
	if _, err := s.Mover.Move(ctx, "acme", "cell-2"); err != nil {
		t.Error(err)
	}
	place(front3, "after-the-outage")
	eventually(t, "the restarted router has the newest map", func() bool { return again.Maps.Status().Source == "map store" })
	s.verdictWithoutMoves()
}

// verdictWithoutMoves is for tests in which rows are kept for an hour.
func (s *service) verdictWithoutMoves() {
	s.t.Helper()
	for _, name := range s.CellNames() {
		for s.Cell(name).DB.Confirm(100) > 0 {
		}
	}
	if v := s.ledger.Check(func(customer string) *cells.DB {
		e, _ := s.Store.Entry(customer)
		return s.Cell(e.Cell).DB
	}); !v.OK() || v.Acked == 0 {
		s.t.Errorf("%+v", v)
	}
}

func glob(t *testing.T, dir, name string) []string {
	t.Helper()
	found, err := filepath.Glob(filepath.Join(dir, name))
	if err != nil {
		t.Fatal(err)
	}
	return found
}

var errDied = errors.New("the mover died")

// FAILURE TEST from the design: a move is crashed after each of its calls,
// one after the other, while the customer orders all the time through two
// routers. Another mover takes over. Before the map has changed the customer
// may end up in either cell, afterwards only in the new one.
func TestMoverDiesAfterEveryCall(t *testing.T) {
	// The lease is what each death costs. Much shorter, and movers on a busy
	// machine lose it while they are still at work.
	s := start(t, cells.Config{Cells: 2, Lease: 400 * time.Millisecond, Safety: 20 * time.Millisecond, Sweep: 5 * time.Millisecond,
		Router: cells.RouterConfig{Poll: 30 * time.Millisecond, Hold: 20 * time.Second}})
	s.pause = 10 * time.Millisecond // the customer grows with each order, and every move copies all of them
	s.add("acme", "neighbour")
	s.Run()
	_, a := s.router("router-1")
	_, b := s.router("router-2")
	buyer := s.buy("acme", a.URL, b.URL)
	other := s.buy("neighbour", a.URL, b.URL)
	// Every mover dies after the first call after which none has died yet. When
	// one gets through, there is no such call left. Counting calls would not do:
	// on a busy machine one move needs a call more than the next one.
	died := map[string]bool{}
	for moves := 1; ; moves++ {
		from, _ := s.Store.Entry("acme")
		to := map[string]string{"cell-1": "cell-2", "cell-2": "cell-1"}[from.Cell]
		calls, last := map[string]int{}, ""
		mover := s.NewMover(fmt.Sprintf("mover-%d", moves), cells.MoverConfig{Hook: func(p cells.Progress) error {
			call := string(p.Move.State) + " " + p.Call
			calls[call]++
			last = fmt.Sprint(call, " ", calls[call])
			if died[last] || calls[call] > 3 { // of a page or a piece of the log there may be any number
				return nil
			}
			died[last] = true
			return errDied
		}})
		m, err := mover.Move(ctx, "acme", to)
		eventually(t, "somebody has finished the move", func() bool { return len(s.Store.Moves()) == 0 })
		m, _ = s.Store.Move(m.ID)
		now, _ := s.Store.Entry("acme")
		switch {
		case m.State == cells.Done && now == (cells.Entry{Cell: to, Epoch: from.Epoch + 1}):
		case m.State == cells.Aborted && now == from:
		default:
			t.Errorf("died after %s: %+v, and the map says %+v", last, m, now)
		}
		if err == nil {
			break
		}
		// A mover that was too slow for its lease was replaced. The next one
		// tries again.
		if !errors.Is(err, errDied) && !errors.Is(err, cells.ErrStaleMover) {
			t.Errorf("after %s: %v", last, err)
		}
		if moves == 200 {
			t.Fatalf("no mover gets through: %v", died)
		}
	}
	for _, want := range []string{"copying stage", "following changes", "switching fence", "switched switch", "switched activate", "switched leave", "cleaning advance"} {
		if !died[want+" 1"] {
			t.Errorf("no mover died after %q: %v", want, died)
		}
	}
	s.stop.Store(true)
	s.wg.Wait()
	if s.refused(buyer)+s.refused(other) != 0 {
		t.Errorf("refused: %v and %v", buyer.Refused, other.Refused)
	}
	s.verdict()
}

// A cell is killed under load. Its customers get a quick refusal and find
// everything again when it is back. The others notice nothing.
func TestKilledCell(t *testing.T) {
	s := start(t, cells.Config{Cells: 3, Router: cells.RouterConfig{Poll: 10 * time.Millisecond, Failures: 3}})
	s.add("acme", "globex", "initech") // one in each cell
	_, front := s.router("router-1")
	victim := s.buy("acme", front.URL)
	var others []*shopper.Shopper
	for _, c := range []string{"globex", "initech"} {
		x := s.buy(c, front.URL)
		others = append(others, x)
	}
	time.Sleep(50 * time.Millisecond)
	c := s.Cell("cell-1")
	c.Kill()
	probe := s.shopper("acme", front.URL)
	eventually(t, "its customer is refused", func() bool {
		return probe.Do(ctx, http.MethodGet, "/v1/total", "", "").Reason() == "cell_unavailable"
	})
	for i := 0; i < 20; i++ {
		if a := probe.Do(ctx, http.MethodGet, "/v1/total", "", ""); a.Status != 503 {
			t.Errorf("a dead cell answered: %d %s", a.Status, a.Body)
		}
	}
	for _, name := range []string{"cell-2", "cell-3"} { // nobody else took over
		if o, _ := s.Cell(name).DB.Status("acme"); o.State != cells.None {
			t.Errorf("%s has the customer: %+v", name, o)
		}
	}
	c.Revive(ctx)
	eventually(t, "it is served again", func() bool { _, status := probe.Total(ctx); return status == 200 })
	s.stop.Store(true)
	s.wg.Wait()
	for _, x := range others {
		if s.refused(x) != 0 {
			t.Errorf("%s, in another cell: %v", x.Customer, x.Refused)
		}
	}
	if s.refused(victim) == 0 {
		t.Error("the customer of the dead cell noticed nothing")
	}
	s.verdict()
}

// One client's order crashes the server that gets it, and the client sends it
// again and again. Its cell suffers, the others do not.
func TestCrashingRequestStaysInItsCell(t *testing.T) {
	s := start(t, cells.Config{Cells: 2, Servers: 3, Lab: true, Restart: 100 * time.Millisecond, Router: cells.RouterConfig{Poll: 10 * time.Millisecond}})
	s.add("acme", "globex")
	_, front := s.router("router-1")
	other := s.buy("globex", front.URL)
	bad := s.shopper("acme", front.URL)
	for i := 0; i < 15; i++ {
		bad.Do(ctx, http.MethodPost, "/v1/orders", "k", `{"item":"`+cells.CrashItem+`","cents":1}`)
		time.Sleep(10 * time.Millisecond)
	}
	if n := s.Cell("cell-1").Crashes(); n < 3 {
		t.Errorf("only %d crashes", n)
	}
	eventually(t, "the servers are back", func() bool { _, status := bad.Total(ctx); return status == 200 })
	s.stop.Store(true)
	s.wg.Wait()
	if s.Cell("cell-2").Crashes() != 0 || s.refused(other) != 0 {
		t.Errorf("it got out: %v", other.Refused)
	}
	s.verdict()
}

// A bad release reaches one cell, is noticed and taken back, while customers
// order in all cells.
func TestBadReleaseReachesOneCell(t *testing.T) {
	s := start(t, cells.Config{Cells: 3, Defects: map[string]cells.Defect{"v2": {Every: 3}}, Router: cells.RouterConfig{Poll: 10 * time.Millisecond},
		Release: cells.ReleaseConfig{Bake: time.Minute, Check: 5 * time.Millisecond}})
	s.add("acme", "globex", "initech")
	_, front := s.router("router-1")
	var all []*shopper.Shopper
	for _, c := range []string{"acme", "globex", "initech"} {
		x := s.buy(c, front.URL)
		all = append(all, x)
	}
	time.Sleep(50 * time.Millisecond)
	if err := s.StartRelease("v2"); err != nil {
		t.Fatal(err)
	}
	eventually(t, "it is taken back", func() bool {
		diary := s.Overview().Release
		return len(diary) > 0 && diary[len(diary)-1].What == cells.TakenBack
	})
	s.stop.Store(true)
	s.wg.Wait()
	hit := 0
	for _, x := range all {
		if s.refused(x) > 0 {
			hit++
		}
	}
	if hit != 1 {
		t.Errorf("%d of 3 customers were hit: %+v", hit, s.Overview().Release)
	}
	for _, c := range s.Overview().Cells {
		if c.Version != "v1" {
			t.Errorf("%s still has %s", c.Name, c.Version)
		}
	}
	s.verdict()
}

// What a client can forge, and what reaches a cell.
func TestTheCustomerComesFromTheToken(t *testing.T) {
	s := start(t, cells.Config{Cells: 2, Router: cells.RouterConfig{Poll: 10 * time.Millisecond}})
	s.add("acme", "globex")
	_, front := s.router("router-1")
	mine := s.shopper("acme", front.URL)
	mine.Order(ctx, "k", 7)
	req, _ := http.NewRequest("GET", front.URL+"/v1/total", nil)
	req.Header.Set("Authorization", "Bearer "+mine.Login)
	for _, h := range []string{"X-Customer", "X-To", "X-Epoch", "X-Signature"} {
		req.Header.Set(h, "globex")
	}
	resp, err := front.Client().Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		t.Errorf("%d", resp.StatusCode)
	}
	if total, _ := mine.Total(ctx); total.Orders != 1 || total.Cents != 7 {
		t.Errorf("%+v", total)
	}
	for _, url := range s.Cell("cell-2").URLs() { // straight to the cell, past the router
		x := s.shopper("globex", url)
		if a := x.Do(ctx, http.MethodGet, "/v1/total", "", ""); a.Status != 401 || !strings.Contains(string(a.Body), "unsigned") {
			t.Errorf("%d %s", a.Status, a.Body)
		}
	}
}

// A HEAD gets no body, and the cell says "moved" in the body. A client that
// asks with HEAD through a router with an old map must see what a GET would
// have seen, and never the word that is meant for the router.
func TestHeadAfterAMove(t *testing.T) {
	s := start(t, cells.Config{Cells: 2, Router: cells.RouterConfig{Poll: time.Hour}})
	s.add("acme")
	r, front := s.router("router-1")
	eventually(t, "the router has the map", func() bool { return r.Maps.Status().Customers == 1 })
	if _, err := s.Mover.Move(ctx, "acme", "cell-2"); err != nil {
		t.Fatal(err)
	}
	x := s.shopper("acme", front.URL)
	if a := x.Do(ctx, http.MethodHead, "/v1/total", "", ""); a.Status != 200 || len(a.Body) != 0 {
		t.Errorf("%d %q", a.Status, a.Body)
	}
	if r.Redirects() != 1 {
		t.Errorf("%d redirects: the map was not old", r.Redirects())
	}
}
