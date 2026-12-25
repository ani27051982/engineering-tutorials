// The property test. Customers order all the time while everything goes
// wrong that can: messages are lost, answers are lost, commands arrive long
// after their time, cells and servers die, the map store disappears, routers
// restart, movers die at any step or fall asleep and wake up after somebody
// else has taken over.
//
// Two things must hold in every such history. At no moment do two cells
// serve one customer. And every order that was acknowledged is there
// exactly once, confirmed exactly once.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"errors"
	"fmt"
	"math/rand/v2"
	"net/http"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
	"tutorials/system-design/scalability/cell-based-architecture/internal/ledger"
	"tutorials/system-design/scalability/cell-based-architecture/internal/vnet"
)

// ChaosConfig sizes one history.
type ChaosConfig struct {
	Seed      uint64
	Customers int
	Time      time.Duration // of trouble; after that everything heals
	Dir       string        // for the routers' copies of the map
	Unsafe    cells.Unsafe  // to see the test fail
}

// ChaosResult is what happened in one history.
type ChaosResult struct {
	ledger.Verdict
	Moves, Finished, CalledOff int
	TakenOver                  int // moves that a second mover had to finish
	MoverDeaths, Sleepers      int
	Faults                     map[string]int
	Redirects                  int // calls with an old map
	StaleReads                 int // a read that did not show an order acknowledged before
	Open                       int // moves that never ended: must be 0
}

var errDead = errors.New("killed by the test")

// Chaos plays one history.
func Chaos(cfg ChaosConfig) ChaosResult {
	rnd := rand.New(rand.NewPCG(cfg.Seed, 7))
	res := ChaosResult{Faults: map[string]int{}}
	w := NewWorld(cells.Config{Cells: 3, Servers: 2, MaxSize: 1000, Dir: cfg.Dir, Lab: true, Lease: 700 * time.Millisecond, Safety: 2 * time.Second,
		Sweep: 150 * time.Millisecond, Restart: 300 * time.Millisecond,
		Router: cells.RouterConfig{Rate: 1e6, Burst: 1e6, Timeout: 200 * time.Millisecond, Hold: 400 * time.Millisecond, Poll: 400 * time.Millisecond},
		Mover:  cells.MoverConfig{Timeout: 100 * time.Millisecond}}, time.Millisecond)
	w.Run()

	var names []string
	for i := 0; i < cfg.Customers; i++ {
		names = append(names, fmt.Sprintf("customer-%d", i))
	}
	doors := make([]string, 3)
	for i := range doors {
		_, doors[i] = w.Door(fmt.Sprintf("router-%d", i))
	}
	w.SignUp(1, names...)

	trouble := true
	w.Net.Judge = func(r *http.Request) vnet.Fault {
		if !trouble || rnd.IntN(100) >= 6 {
			return vnet.Fault{}
		}
		if r.Header.Get("X-To") == "" { // a client that gets no answer sends its order again
			res.Faults["client's answer lost"]++
			return vnet.Fault{LoseAnswer: true}
		}
		switch rnd.IntN(3) {
		case 0:
			res.Faults["request lost"]++
			return vnet.Fault{LoseRequest: true}
		case 1:
			res.Faults["answer lost"]++
			return vnet.Fault{LoseAnswer: true}
		default:
			res.Faults["request late"]++
			return vnet.Fault{Late: time.Duration(rnd.IntN([]int{130, 3000}[rnd.IntN(2)])) * time.Millisecond}
		}
	}

	busy := cfg.Customers
	for _, c := range names {
		w.Clock.Go(func() {
			defer func() { busy-- }()
			s := w.Shopper(c, "")
			s.Timeout = time.Second
			s.Base = func() string { return doors[rnd.IntN(len(doors))] } // some know the newest map, some do not
			for n := 0; trouble; n++ {
				s.Order(w.Ctx, fmt.Sprintf("%s-order-%d", c, n), int64(1+rnd.IntN(5000)))
				if t, status := s.Total(w.Ctx); status == http.StatusOK && t.Orders < n+1 {
					res.StaleReads++
				}
				_ = w.Clock.Sleep(w.Ctx, time.Duration(rnd.IntN(60))*time.Millisecond)
			}
		})
	}
	// Movers. Some die, some fall asleep in the middle for longer than their
	// lease and then go on as if nothing had happened.
	for i := 0; i < 2; i++ {
		w.Clock.Go(func() {
			for trouble {
				limit := rnd.IntN(60)
				kind := rnd.IntN(4)
				mover := w.NewMover(fmt.Sprintf("mover-x%d", i), cells.MoverConfig{Page: 5, Gap: 2, Timeout: 100 * time.Millisecond, Unsafe: cfg.Unsafe, Hook: func(cells.Progress) error {
					limit--
					switch {
					case limit != 0 || kind > 1:
						return nil
					case kind == 0:
						res.MoverDeaths++
						return errDead
					default:
						res.Sleepers++
						_ = w.Clock.Sleep(w.Ctx, time.Duration(500+rnd.IntN(2500))*time.Millisecond)
						return nil
					}
				}})
				_, _ = mover.Move(w.Ctx, names[rnd.IntN(len(names))], fmt.Sprintf("cell-%d", 1+rnd.IntN(3))) // the journal has the result
				_ = w.Clock.Sleep(w.Ctx, time.Duration(rnd.IntN(200))*time.Millisecond)
			}
		})
	}
	// Everything else that dies and comes back.
	w.Clock.Go(func() {
		for trouble {
			_ = w.Clock.Sleep(w.Ctx, time.Duration(100+rnd.IntN(900))*time.Millisecond)
			c := w.Cell(fmt.Sprintf("cell-%d", 1+rnd.IntN(3)))
			away := time.Duration(rnd.IntN(700)) * time.Millisecond
			switch rnd.IntN(4) {
			case 0:
				res.Faults["cell killed"]++
				c.Kill()
				_ = w.Clock.Sleep(w.Ctx, away)
				c.Revive(w.Ctx)
			case 1:
				res.Faults["map store away"]++
				w.StopStore()
				_ = w.Clock.Sleep(w.Ctx, away)
				check(w.StartStore())
			case 2:
				res.Faults["router restarted"]++
				i := rnd.IntN(len(doors))
				_, doors[i] = w.Door(fmt.Sprintf("router-%d", i))
			default:
				res.Faults["server crashed"]++
				w.Shopper(names[rnd.IntN(len(names))], doors[0]).Do(w.Ctx, http.MethodPost, "/v1/orders", "crash", `{"item":"`+cells.CrashItem+`","cents":1}`)
			}
		}
	})
	w.Clock.RunFor(cfg.Time)
	trouble = false
	for i := 0; i < 600 && (busy > 0 || len(w.unfinished()) > 0); i++ {
		w.Clock.RunFor(100 * time.Millisecond)
	}
	res.Open = len(w.unfinished()) + busy
	res.Verdict = w.Verdict()
	for id := uint64(1); ; id++ {
		m, err := w.Store.Move(id)
		if err != nil {
			break
		}
		res.Moves++
		res.Finished += one(m.State == cells.Done)
		res.CalledOff += one(m.State == cells.Aborted)
		// The rows are deleted by a sweeper in any case: that is one term.
		res.TakenOver += one(m.Term > 2 || (m.Term == 2 && m.State == cells.Aborted))
	}
	for _, r := range w.Routers {
		res.Redirects += r.Redirects()
	}
	return res
}

func (w *World) unfinished() []cells.Move { return w.Store.Moves() }

func one(b bool) int {
	if b {
		return 1
	}
	return 0
}
