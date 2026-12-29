//go:build regression

// Regression tests: the golden files, the tables of the README against
// them, and one test for each bug that is easy to bring back. The name says
// which bug.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/scenarios"
	"tutorials/system-design/scalability/cell-based-architecture/internal/shopper"
	"tutorials/system-design/scalability/cell-based-architecture/internal/sim"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vclock"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vnet"
)

func TestGolden(t *testing.T) {
	for _, name := range scenarios.Names {
		t.Run(name, func(t *testing.T) {
			t.Parallel()
			want, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatal(err)
			}
			result := scenarios.Run(name)
			got, err := json.MarshalIndent(result, "", "  ")
			if err != nil {
				t.Fatal(err)
			}
			if string(got)+"\n" != string(want) {
				t.Errorf("%s has changed; run make golden if that is intended, and read the diff", name)
			}
			for _, w := range result.Wrong() {
				t.Error(w)
			}
			page, err := os.ReadFile(filepath.Join("..", "..", "README.md"))
			if err != nil {
				t.Fatal(err)
			}
			for _, s := range result.Sections() {
				if !strings.Contains(string(page), s.Text) {
					t.Errorf("README.md does not show this table (%s):\n%s", s.Title, s.Text)
				}
			}
		})
	}
}

// world is a system in virtual time with acme in cell-1 and n orders, which
// nobody confirms, so that they stay as they are.
func world(t *testing.T, cfg cells.Config, n int) (*sim.World, string) {
	t.Helper()
	if cfg.Cells == 0 {
		cfg.Cells = 2
	}
	cfg.Mover.Timeout, cfg.Lease = 100*time.Millisecond, time.Second
	w := sim.NewWorld(cfg, time.Millisecond)
	t.Cleanup(w.End)
	_, door := w.Door("router-1")
	w.SignUp(1, "acme")
	w.Do(func() {
		s := w.Shopper("acme", door)
		for i := 0; i < n; i++ {
			s.Order(w.Ctx, fmt.Sprintf("old-%d", i), 100)
		}
	})
	return w, door
}

func inner(r *http.Request, op string) bool {
	return r.Header.Get("X-To") != "" && strings.HasSuffix(r.URL.Path, "/control/"+op)
}

func state(w *sim.World, cell string) cells.State {
	o, _ := w.Cell(cell).DB.Status("acme")
	return o.State
}

// The write passes a check of ownership, the customer is fenced and copied,
// and then the write is committed: acknowledged, and in no copy. The check
// and the write must be one commit.
func TestRegression_WriteBetweenTheOwnershipCheckAndTheFence(t *testing.T) {
	for round := 0; round < 50; round++ {
		db := cells.NewDB()
		if err := db.OpenNew("acme"); err != nil {
			t.Fatal(err)
		}
		var wg sync.WaitGroup
		var mu sync.Mutex
		acked := 0
		for i := 0; i < 8; i++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				for k := 0; ; k++ {
					if _, _, err := db.Create(cells.Call{Customer: "acme", Epoch: 1}, fmt.Sprint(i, "-", k), "x", 1); err != nil {
						if !errors.Is(err, cells.ErrPaused) {
							t.Error(err)
						}
						return
					}
					mu.Lock()
					acked++
					mu.Unlock()
				}
			}()
		}
		time.Sleep(100 * time.Microsecond)
		end, err := db.Fence(cells.Token{Move: 1, Term: 1, Step: 1}, "acme", 1)
		if err != nil {
			t.Fatal(err)
		}
		_, atFence := db.Status("acme")
		wg.Wait()
		rows, to, more, err := db.Changes("acme", end, 10)
		_, after := db.Status("acme")
		if len(rows) != 0 || more != 0 || err != nil || after != atFence || after.Orders != acked || to < end {
			t.Fatalf("%d orders at the fence, %d acknowledged, %d after it", atFence.Orders, acked, after.Orders)
		}
	}
}

// The map has changed and the answer to the mover got lost. A mover that
// takes this for a failure opens the source again: two owners.
func TestRegression_LostAnswerToTheSwitchTakenForAFailure(t *testing.T) {
	for _, lost := range []int{1, 3} { // once, and every time that the mover asks
		w, _ := world(t, cells.Config{}, 5)
		n := 0
		w.Net.Judge = func(r *http.Request) vnet.Fault {
			if inner(r, "switch") {
				n++
			}
			return vnet.Fault{LoseAnswer: inner(r, "switch") && n <= lost}
		}
		w.Do(func() {
			if _, err := w.Mover.Move(w.Ctx, "acme", "cell-2"); err != nil {
				t.Errorf("lost %d times: %v", lost, err)
			}
		})
		if e, _ := w.Store.Entry("acme"); e.Cell != "cell-2" || state(w, "cell-1") != cells.Moved || state(w, "cell-2") != cells.Active {
			t.Errorf("lost %d times: map %+v, source %q, target %q", lost, e, state(w, "cell-1"), state(w, "cell-2"))
		}
	}
}

// The request to switch is late. The mover gives up, calls the move off and
// opens the source. Then the request arrives. If the store still carries it
// out, the map names a cell that does not have the customer.
func TestRegression_LateSwitchAfterTheMoveWasCalledOff(t *testing.T) {
	w, _ := world(t, cells.Config{}, 5)
	late := 0
	w.Net.Judge = func(r *http.Request) vnet.Fault {
		if inner(r, "switch") {
			late++
			return vnet.Fault{Late: 6 * time.Second} // after the last try, and before the signature is too old
		}
		return vnet.Fault{}
	}
	w.Do(func() {
		if _, err := w.Mover.Move(w.Ctx, "acme", "cell-2"); !errors.Is(err, cells.ErrCalledOff) {
			t.Errorf("%v", err)
		}
	})
	w.Clock.RunFor(20 * time.Second)
	if e, _ := w.Store.Entry("acme"); late != 3 || e != (cells.Entry{Cell: "cell-1", Epoch: 1}) || state(w, "cell-1") != cells.Active {
		t.Errorf("%d late requests: map %+v, source %q", late, e, state(w, "cell-1"))
	}
}

// A mover falls asleep right before it sends the fence. Another one calls
// the move off. The first one wakes up and sends its fence: the customer
// would wait for ever, because no mover is left to open the cell. The way
// back must therefore always leave a newer token in the source, also when
// there was nothing to open.
func TestRegression_SleepingMoverFencesTheCustomerForGood(t *testing.T) {
	w, door := world(t, cells.Config{}, 5)
	fences := 0
	w.Net.Judge = func(r *http.Request) vnet.Fault {
		if inner(r, "fence") {
			fences++
			return vnet.Fault{Late: 5 * time.Second}
		}
		return vnet.Fault{}
	}
	w.Do(func() { _, _ = w.Mover.Move(w.Ctx, "acme", "cell-2") }) // called off: the fence got no answer
	w.Clock.RunFor(30 * time.Second)
	if fences != 3 || state(w, "cell-1") != cells.Active {
		t.Errorf("%d late fences, and the source is %q", fences, state(w, "cell-1"))
	}
	w.Do(func() {
		if _, status := w.Shopper("acme", door).Total(w.Ctx); status != 200 {
			t.Errorf("status %d", status)
		}
	})
}

// The same with a take-over: the mover sleeps longer than its lease, the
// sweeper calls the move off, and then the sleeper goes on. Both work on the
// same move, so only the term tells them apart.
func TestRegression_MoverWakesUpAfterATakeOver(t *testing.T) {
	w, _ := world(t, cells.Config{Sweep: 100 * time.Millisecond}, 5)
	w.Run()
	slept := false
	w.Net.Judge = func(r *http.Request) vnet.Fault {
		if inner(r, "fence") && !slept {
			slept = true
			_ = w.Clock.Sleep(w.Ctx, 5*time.Second)
		}
		return vnet.Fault{}
	}
	w.Do(func() {
		if _, err := w.NewMover("sleeper", cells.MoverConfig{}).Move(w.Ctx, "acme", "cell-2"); !errors.Is(err, cells.ErrStaleMover) {
			t.Errorf("%v", err)
		}
	})
	w.Clock.RunFor(5 * time.Second)
	if m, _ := w.Store.Move(1); m.State != cells.Aborted || m.Term != 2 || state(w, "cell-1") != cells.Active {
		t.Errorf("%+v, and the source is %q", m, state(w, "cell-1"))
	}
}

// The first request to make room for the copy is late and the mover sends it
// again. The copy is finished and compared, and then the first one arrives
// and wipes it. With one token per mover it would be as good as the second
// one; with a number per command it is old.
func TestRegression_LateStageWipesTheFinishedCopy(t *testing.T) {
	w, _ := world(t, cells.Config{}, 5)
	stages, wait := 0, false
	w.Net.Judge = func(r *http.Request) vnet.Fault {
		if inner(r, "stage") {
			if stages++; stages == 1 {
				return vnet.Fault{Late: 300 * time.Millisecond}
			}
		}
		return vnet.Fault{}
	}
	mover := w.NewMover("mover-2", cells.MoverConfig{Timeout: 100 * time.Millisecond, Hook: func(p cells.Progress) error {
		if p.Call == "status" && p.Cell == "cell-2" && p.Move.State == cells.Switching && p.Copied > 0 && !wait {
			wait = true
			return w.Clock.Sleep(w.Ctx, 400*time.Millisecond) // the late one arrives now
		}
		return nil
	}})
	w.Do(func() {
		if _, err := mover.Move(w.Ctx, "acme", "cell-2"); err != nil {
			t.Error(err)
		}
	})
	if _, d := w.Cell("cell-2").DB.Status("acme"); stages != 2 || !wait || d.Orders != 5 || state(w, "cell-2") != cells.Active {
		t.Errorf("%d orders in the new cell, which is %q", d.Orders, state(w, "cell-2"))
	}
}

// The next page is empty only if the customer places no order meanwhile. A
// copy that waits for an empty page never ends for a busy customer.
func TestRegression_BusyCustomerIsCopiedForEver(t *testing.T) {
	w, _ := world(t, cells.Config{}, 20)
	calls, n := 0, 0
	mover := w.NewMover("mover-2", cells.MoverConfig{Page: 10, Hook: func(cells.Progress) error {
		if calls++; calls > 100 {
			return errors.New("still copying")
		}
		for i := 0; i < 2 && state(w, "cell-1") == cells.Active; i++ {
			n++
			if _, _, err := w.Cell("cell-1").DB.Create(cells.Call{Customer: "acme", Epoch: 1}, fmt.Sprint("busy-", n), "x", 1); err != nil {
				t.Fatal(err)
			}
		}
		return nil
	}})
	w.Do(func() {
		if _, err := mover.Move(w.Ctx, "acme", "cell-2"); err != nil {
			t.Error(err)
		}
	})
}

// The answer to an order gets lost, the customer is moved, and the client
// sends the order again. Without its key in the new cell it is a new order.
func TestRegression_KeyLeftBehindDoublesTheOrder(t *testing.T) {
	for _, leave := range []bool{true, false} {
		w, door := world(t, cells.Config{}, 5)
		w.Do(func() {
			m := w.NewMover("mover-2", cells.MoverConfig{Unsafe: cells.Unsafe{LeaveKeys: leave}})
			if _, err := m.Move(w.Ctx, "acme", "cell-2"); err != nil {
				t.Fatal(err)
			}
			s := w.Shopper("acme", door)
			s.Order(w.Ctx, "old-3", 100)
			if total, _ := s.Total(w.Ctx); (total.Orders == 6) != leave {
				t.Errorf("keys left behind %v: %d orders", leave, total.Orders)
			}
		})
	}
}

// A fenced cell cannot know whether the new one is open already. If it goes
// on answering reads, a router with an old map shows the customer a list
// without the order that was acknowledged a moment ago.
func TestRegression_FencedCellStillAnswersReads(t *testing.T) {
	w, _ := world(t, cells.Config{}, 5)
	reads := 0
	mover := w.NewMover("mover-2", cells.MoverConfig{Hook: func(p cells.Progress) error {
		if p.Move.State == cells.Switched && p.Call == "activate" {
			old := cells.Call{Customer: "acme", Epoch: 1}
			_, err1 := w.Cell("cell-1").DB.List(old, 0, 10)
			_, err2 := w.Cell("cell-1").DB.Total(old)
			if !errors.Is(err1, cells.ErrPaused) || !errors.Is(err2, cells.ErrPaused) {
				t.Errorf("the old cell answers: %v, %v", err1, err2)
			}
			reads++
		}
		return nil
	}})
	w.Do(func() { _, _ = mover.Move(w.Ctx, "acme", "cell-2") })
	if reads != 1 {
		t.Error("the moment did not come")
	}
}

// acme moves away and comes back within the safety period. The clean-up of
// the first move then finds a customer who lives there again.
func TestRegression_CleanUpDeletesACustomerWhoCameBack(t *testing.T) {
	w, door := world(t, cells.Config{Safety: time.Minute}, 5)
	w.Do(func() {
		for _, to := range []string{"cell-2", "cell-1"} {
			if _, err := w.Mover.Move(w.Ctx, "acme", to); err != nil {
				t.Fatal(err)
			}
		}
		_ = w.Clock.Sleep(w.Ctx, 2*time.Minute)
		if n, err := w.Mover.Sweep(w.Ctx); n != 2 || err != nil {
			t.Errorf("%d %v", n, err)
		}
		if total, status := w.Shopper("acme", door).Total(w.Ctx); status != 200 || total.Orders != 5 {
			t.Errorf("%d: %+v", status, total)
		}
	})
}

// The lease of a move that only waits for its clean-up, or of a mover that
// could not reach a cell, must not keep the next one away.
func TestRegression_WaitingMoveKeepsItsLease(t *testing.T) {
	w, _ := world(t, cells.Config{Safety: 10 * time.Millisecond}, 1)
	w.Do(func() {
		if _, err := w.Mover.Move(w.Ctx, "acme", "cell-2"); err != nil {
			t.Fatal(err)
		}
		_ = w.Clock.Sleep(w.Ctx, 20*time.Millisecond) // much less than the lease
		w.Cell("cell-1").Kill()
		if n, err := w.Mover.Sweep(w.Ctx); n != 1 || err == nil {
			t.Errorf("with a dead cell: %d %v", n, err)
		}
		w.Cell("cell-1").Revive(w.Ctx)
		if n, err := w.Mover.Sweep(w.Ctx); n != 1 || err != nil {
			t.Errorf("right after that: %d %v", n, err)
		}
	})
}

// Two things send a request twice behind your back: a router that tries the
// next server, and Go's HTTP client, which repeats a request with a header
// called Idempotency-Key when its connection breaks. A request that crashes
// servers then takes down one after the other. Real ports, because it is the
// reused connection that matters.
func TestRegression_RouterSendsACrashingRequestToTheNextServer(t *testing.T) {
	p, err := cells.NewPlatform(cells.Config{Cells: 1, Servers: 4, Lab: true, Restart: time.Hour})
	if err != nil {
		t.Fatal(err)
	}
	defer p.Stop() // not Close: the restart of the server is an hour away
	r := p.NewRouter("router-1")
	front := httptest.NewServer(p.Handler(r))
	defer front.Close()
	ctx := context.Background()
	if _, err := p.Placer.Add(ctx, "acme", 1); err != nil {
		t.Fatal(err)
	}
	if err := r.Refresh(ctx); err != nil {
		t.Fatal(err)
	}
	s := &shopper.Shopper{Customer: "acme", Login: p.Logins.Issue("acme", time.Hour), Base: func() string { return front.URL }, Net: http.DefaultTransport, Clock: cells.RealClock()}
	for i := 0; i < 8; i++ { // opens a connection to every server
		if _, status := s.Total(ctx); status != 200 {
			t.Fatal(status)
		}
	}
	for want := 1; want <= 2; want++ {
		if a := s.Do(ctx, http.MethodPost, "/v1/orders", "k", `{"item":"`+cells.CrashItem+`","cents":1}`); a.Status != 502 || a.Reason() != "broken" {
			t.Errorf("%d %s", a.Status, a.Body)
		}
		if n := p.Cell("cell-1").Crashes(); n != want {
			t.Fatalf("%d requests crashed %d servers", want, n)
		}
	}
	if _, status := s.Total(ctx); status != 200 {
		t.Errorf("the servers that are left: %d", status)
	}
}

// Five requests of a new customer arrive at the same moment, and the router
// has never heard of the customer. The first one asks for a new map. The
// others must not say "unknown" just because somebody is asking already.
func TestRegression_NewCustomerIsUnknownWhileAnotherRequestAsks(t *testing.T) {
	w, _ := world(t, cells.Config{Router: cells.RouterConfig{Poll: time.Hour}}, 0)
	_, door := w.Door("router-2")
	w.Clock.RunFor(time.Second)
	w.SignUp(1, "newcomer")
	statuses := map[int]int{}
	for i := 0; i < 5; i++ {
		w.Clock.Go(func() {
			_, status := w.Shopper("newcomer", door).Total(w.Ctx)
			statuses[status]++
		})
	}
	w.Clock.RunFor(time.Second)
	if statuses[200] != 5 {
		t.Errorf("%v", statuses)
	}
}

// A router whose map store is down learns from the old cell where the
// customer is. If it waited for the store instead, a move just before an
// outage would lock the customer out of every router that has not polled.
func TestRegression_OldMapAndNoMapStoreLocksACustomerOut(t *testing.T) {
	w, door := world(t, cells.Config{Router: cells.RouterConfig{Poll: time.Hour}}, 5)
	w.Do(func() {
		if _, err := w.Mover.Move(w.Ctx, "acme", "cell-2"); err != nil {
			t.Fatal(err)
		}
		w.StopStore()
		s := w.Shopper("acme", door)
		if total, status := s.Total(w.Ctx); status != 200 || total.Orders != 5 {
			t.Errorf("%d %+v", status, total)
		}
	})
}

// One dead cell must not make the router's health check fail: the load
// balancer in front would take out all routers and with them all cells.
func TestRegression_DeadCellFailsTheHealthCheckOfTheRouter(t *testing.T) {
	w, door := world(t, cells.Config{}, 1)
	w.Cell("cell-1").Kill()
	w.StopStore()
	w.Do(func() {
		if a := w.Shopper("acme", door).Do(w.Ctx, http.MethodGet, "/health", "", ""); a.Status != 200 {
			t.Errorf("%d %s", a.Status, a.Body)
		}
	})
}

// A release that ruins everything for five customers adds next to nothing to
// the error rate of a cell. A controller that looks at the rate only brings
// it everywhere.
func TestRegression_FewCustomersHideInTheErrorRate(t *testing.T) {
	r := sim.RunRollout(sim.ReleaseCase{Name: "five", FailPct: 100, Customers: 5}, 4, false, 30*time.Minute, 1)
	if r.CellsWith != 1 || r.FoundMin < 0 || !strings.Contains(r.Why, "cut off") {
		t.Errorf("%+v", r)
	}
}

// Compared over all the time since its deployment, a cell that has run well
// for hours can fail for a long while before the average shows it.
func TestRegression_GoodHoursHideACellThatFailsLate(t *testing.T) {
	r := sim.RunRollout(sim.ReleaseCase{Name: "late", FailPct: 3, After: 100 * time.Minute}, 10, false, 30*time.Minute, 1)
	if r.FoundMin < 100 || r.FoundMin > 115 {
		t.Errorf("found after %v minutes: %+v", r.FoundMin, r)
	}
}

// The server is started again with the same key for the map and the same
// folder. The store counts from 1 again and reaches the very version that the
// router finds on its disk, with the addresses of last time. If only the
// version counts, the router waits for a newer one and calls dead ports.
func TestRegression_RestartedStoreLooksOlderThanTheCopyOnDisk(t *testing.T) {
	keys, err := cells.ParseKeys("map", "k1:"+strings.Repeat("ab", 16))
	if err != nil {
		t.Fatal(err)
	}
	dir := t.TempDir()
	for start := 1; start <= 2; start++ {
		clock := vclock.New()
		network := vnet.New(clock, 0)
		_ = clock.Sleep(context.Background(), time.Duration(start)*time.Hour)
		for i := 0; i < 20*start; i++ { // other ports than last time
			if _, _, err := network.Listen("", http.NotFoundHandler()); err != nil {
				t.Fatal(err)
			}
		}
		p, err := cells.NewPlatform(cells.Config{Clock: clock, Network: network, Cells: 2, Dir: dir, MapKeys: keys})
		if err != nil {
			t.Fatal(err)
		}
		if _, err := p.Placer.Add(context.Background(), "acme", 1); err != nil {
			t.Fatal(err)
		}
		r := p.NewRouter("router-1")
		if start == 2 && r.Maps.Status().Source != "disk" {
			t.Fatalf("no copy on disk: %+v", r.Maps.Status())
		}
		if err := r.Refresh(context.Background()); err != nil {
			t.Error(err)
		}
		door, _, err := network.Listen("", r)
		if err != nil {
			t.Fatal(err)
		}
		s := &shopper.Shopper{Customer: "acme", Login: p.Logins.Issue("acme", time.Hour), Base: func() string { return door }, Net: network, Clock: clock}
		if a := s.Do(context.Background(), http.MethodPost, "/v1/orders", "k", `{"item":"x","cents":1}`); a.Status != 201 {
			t.Errorf("start %d: %d %s, map %+v", start, a.Status, a.Body, r.Maps.Status())
		}
		p.Stop()
		clock.Run()
	}
}

// Two movers die: one in the middle of a long copy, and one while a customer
// is fenced, when the sweeper is busy with that copy already. A sweeper that
// takes the moves one after the other lets the second customer wait for it.
func TestRegression_FencedCustomerWaitsForTheCopyOfSomebodyElse(t *testing.T) {
	w, door := world(t, cells.Config{Sweep: 100 * time.Millisecond, Mover: cells.MoverConfig{Page: 1}}, 5)
	w.SignUp(1, "filler", "big") // big lives next to acme
	db := w.Owner("big")
	for i := 0; i < 5000; i++ {
		if _, _, err := db.Create(cells.Call{Customer: "big", Epoch: 1}, fmt.Sprint("k", i), "x", 1); err != nil {
			t.Fatal(err)
		}
	}
	die := func(customer, after string) {
		dead := errors.New("dead")
		_, err := w.NewMover("m", cells.MoverConfig{Hook: func(p cells.Progress) error {
			if p.Call == after {
				return dead
			}
			return nil
		}}).Move(w.Ctx, customer, "cell-2")
		if !errors.Is(err, dead) {
			t.Fatal(err)
		}
	}
	w.Do(func() { die("big", "stage") })
	w.Run()
	w.Do(func() {
		_ = w.Clock.Sleep(w.Ctx, 2*time.Second)
		if m, _ := w.Store.Move(1); m.Term != 2 {
			t.Fatalf("nobody has taken over the long copy yet: %+v", m)
		}
		die("acme", "fence")
		s := w.Shopper("acme", door)
		took, ok := s.Order(w.Ctx, "waits", 1)
		if !ok || took > 1500*time.Millisecond { // the lease is one second
			t.Errorf("acme waited %v, refused %v", took, s.Refused)
		}
	})
	if m, _ := w.Store.Move(1); m.State != cells.Copying {
		t.Errorf("the long copy is over already, so this test proves nothing: %+v", m)
	}
}

// The customer is served by the new cell and only the rows are left to
// delete. The lease ended with the switch, so a sweeper may take that over
// from the mover. The mover must not report the finished move as an error.
func TestRegression_FinishedMoveIsReportedAsAnError(t *testing.T) {
	w, _ := world(t, cells.Config{Safety: 10 * time.Millisecond}, 5)
	w.Do(func() {
		m, err := w.NewMover("slow", cells.MoverConfig{Hook: func(p cells.Progress) error {
			if p.Move.State == cells.Cleaning && p.Call == "advance" {
				_ = w.Clock.Sleep(w.Ctx, 20*time.Millisecond)
				if n, err := w.Mover.Sweep(w.Ctx); n != 1 || err != nil {
					t.Errorf("%d %v", n, err)
				}
			}
			return nil
		}}).Move(w.Ctx, "acme", "cell-2")
		if err != nil || m.State != cells.Cleaning {
			t.Errorf("%+v %v", m, err)
		}
	})
	if m, _ := w.Store.Move(1); m.State != cells.Done || state(w, "cell-2") != cells.Active {
		t.Errorf("%+v, target %q", m, state(w, "cell-2"))
	}
}

// acme has left cell 1, and a move back is called off. A router that has slept
// since the beginning asks cell 1. If the copy has taken the place of the
// forwarding address, nobody can tell it where acme is.
func TestRegression_MoveBackThatIsCalledOffLosesTheAddress(t *testing.T) {
	w, door := world(t, cells.Config{Router: cells.RouterConfig{Poll: time.Hour}}, 5)
	w.Do(func() {
		if _, err := w.Mover.Move(w.Ctx, "acme", "cell-2"); err != nil {
			t.Fatal(err)
		}
		w.Net.Judge = func(r *http.Request) vnet.Fault { return vnet.Fault{LoseRequest: inner(r, "changes")} }
		if _, err := w.Mover.Move(w.Ctx, "acme", "cell-1"); !errors.Is(err, cells.ErrCalledOff) {
			t.Fatal(err)
		}
		w.Net.Judge = nil
		w.StopStore()
		if total, status := w.Shopper("acme", door).Total(w.Ctx); status != 200 || total.Orders != 5 {
			t.Errorf("%d %+v", status, total)
		}
	})
}

// The operator presses Ctrl-C right after the fence. The move belongs to the
// platform and not to that one request, so it goes on.
func TestRegression_OperatorWhoLeavesStopsTheMover(t *testing.T) {
	stop, leave := context.WithCancel(context.Background())
	w, door := world(t, cells.Config{Mover: cells.MoverConfig{Hook: func(p cells.Progress) error {
		if p.Call == "fence" {
			leave()
		}
		return nil
	}}}, 5)
	req, err := http.NewRequestWithContext(stop, http.MethodPost, door+"/ops/move", strings.NewReader(`{"customer":"acme","cell":"cell-2"}`))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Authorization", "Bearer "+w.Operators.Issue("operator", time.Hour))
	answer := httptest.NewRecorder()
	w.Do(func() { w.Handler(w.Routers[0]).ServeHTTP(answer, req) })
	if answer.Code != 200 || stop.Err() == nil || state(w, "cell-2") != cells.Active || state(w, "cell-1") != cells.Moved {
		t.Errorf("%d %s: source %q, target %q", answer.Code, answer.Body, state(w, "cell-1"), state(w, "cell-2"))
	}
}

// The property test has to find the bugs that it is there for, or it proves
// nothing.
func TestRegression_PropertyTestWithoutTeeth(t *testing.T) {
	for seed := uint64(1); ; seed++ {
		r := sim.Chaos(sim.ChaosConfig{Seed: seed, Customers: 4, Time: 5 * time.Second, Dir: t.TempDir(), Unsafe: cells.Unsafe{SkipFence: true, Overlap: 300 * time.Millisecond}})
		if r.TwoOwners > 0 && r.Lost > 0 {
			return
		}
		if seed == 10 {
			t.Fatal("moves without a fence went unnoticed")
		}
	}
}
