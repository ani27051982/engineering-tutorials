//go:build integration

// Many goroutines at once, judged by the oracle.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"context"
	"fmt"
	"math/rand/v2"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
	"tutorials/system-design/full-systems/permission-service/internal/oracle"
)

// TestConcurrentChecksMatchTheOracle runs checks from many goroutines while
// others write, replicas apply commits, the index stops, starts and is
// rebuilt, and old versions are cleaned up. Then every single answer is
// compared with the oracle at the version it was given for, and that version
// with the token. Run it with -race too (make test-race).
func TestConcurrentChecksMatchTheOracle(t *testing.T) {
	ctx := context.Background()
	c, err := ps.NewCluster(ps.ClusterConfig{
		Regions: []ps.RegionConfig{{Name: "us-east"}, {Name: "eu-west", Lag: 3 * time.Millisecond, RTT: time.Millisecond}, {Name: "ap-south", Lag: 20 * time.Millisecond, RTT: time.Millisecond}},
		Servers: 2, Check: ps.CheckConfig{Rounding: 15 * time.Millisecond, HotReads: 2, Answers: 60, Tuples: 200},
		Retention: time.Hour,
	})
	if err != nil {
		t.Fatal(err)
	}
	tuple := func(r *rand.Rand) ps.Tuple {
		g, h, d, f, u := r.IntN(6), r.IntN(6), r.IntN(5), r.IntN(4), r.IntN(6)
		return ps.MustTuple([]string{
			fmt.Sprintf("group:%d#member@user:%d", g, u), fmt.Sprintf("group:%d#member@group:%d#member", g, h),
			fmt.Sprintf("doc:%d#viewer@group:%d#member", d, g), fmt.Sprintf("doc:%d#parent@folder:%d", d, f),
			fmt.Sprintf("folder:%d#viewer@group:%d#member", f, g), fmt.Sprintf("folder:%d#parent@folder:%d", f, r.IntN(4)),
			fmt.Sprintf("doc:%d#banned@group:%d#member", d, g), fmt.Sprintf("doc:%d#editor@user:%d", d, u),
		}[r.IntN(8)])
	}
	if err := c.Start(); err != nil {
		t.Fatal(err)
	}
	defer c.Stop()

	type seen struct {
		q       ps.Ask
		needed  ps.Version
		version ps.Version
		allowed bool
	}
	var all []seen
	var mu sync.Mutex
	var token atomic.Value
	token.Store("")
	var done atomic.Bool
	var followed atomic.Int64 // the newest version that the oracle has
	var writers, checkers sync.WaitGroup
	for w := 0; w < 2; w++ {
		writers.Add(1)
		go func() {
			defer writers.Done()
			r := rand.New(rand.NewPCG(uint64(w), 1))
			for i := 0; i < 1500; i++ {
				snap, err := c.Main.Write(ctx, []ps.Change{{Add: r.IntN(5) > 1, Tuple: tuple(r)}}, nil)
				if err != nil {
					t.Error(err)
					return
				}
				token.Store(c.Tokens.Issue(snap))
				if x := c.Regions[r.IntN(3)].Index; i%40 == 0 {
					x.Stop()
				} else if i%40 == 20 {
					x.Start()
				}
				if i == 700 && w == 0 {
					// The oracle reads the same log. It must have the part that is cut.
					cut := snap.Version - 5
					for ps.Version(followed.Load()) < cut && !t.Failed() {
						time.Sleep(100 * time.Microsecond)
					}
					c.Main.TrimLog(cut)
				}
				time.Sleep(200 * time.Microsecond)
			}
		}()
	}
	for n := 0; n < 12; n++ {
		checkers.Add(1)
		go func() {
			defer checkers.Done()
			r := rand.New(rand.NewPCG(uint64(n), 2))
			var mine []seen
			for !done.Load() {
				q := ps.CheckRequest{Object: ps.Object{Type: "doc", ID: fmt.Sprint(r.IntN(5))}, Relation: "viewer", User: ps.Object{Type: "user", ID: fmt.Sprint(r.IntN(6))}}
				if r.IntN(2) == 0 {
					q.Token = token.Load().(string)
				}
				limited, cancel := context.WithTimeout(ctx, time.Minute)
				if r.IntN(10) == 0 { // a caller that gives up; whoever waits for its reads must not notice
					cancel()
				}
				d, err := c.Check(limited, c.Regions[r.IntN(3)].Name, q)
				gaveUp := limited.Err() != nil
				cancel()
				if err != nil {
					// The log was cut on purpose, so a region that starts again from
					// a dump may have lost the version in the middle of a check.
					if d.Allowed || !gaveUp && ps.Classify(err) != ps.ErrVersionGone {
						t.Errorf("%v %+v", err, d)
					}
					continue
				}
				mine = append(mine, seen{ps.Ask{Set: ps.Subject{Object: q.Object, Relation: q.Relation}, User: q.User}, d.Needed, d.Version, d.Allowed})
			}
			mu.Lock()
			all = append(all, mine...)
			mu.Unlock()
		}()
	}
	// The writers' commits are followed all along, because the log is cut.
	o := oracle.New(c.Schema)
	synced := make(chan struct{})
	go func() { writers.Wait(); close(synced) }()
	for running := true; running; {
		select {
		case <-synced:
			running = false
		case <-time.After(100 * time.Microsecond):
		}
		if err := o.Sync(c.Main); err != nil {
			t.Fatal(err)
		}
		followed.Store(int64(o.Head()))
	}
	done.Store(true)
	checkers.Wait()
	if len(all) < 1000 {
		t.Fatalf("only %d answers", len(all))
	}
	yes := 0
	for _, a := range all {
		if a.version < a.needed {
			t.Fatalf("a check that needed version %d was evaluated at %d", a.needed, a.version)
		}
		if o.Allowed(a.version, a.q) != a.allowed {
			t.Fatalf("%v@%v at version %d: the service said %v", a.q.Set, a.q.User, a.version, a.allowed)
		}
		if a.allowed {
			yes++
		}
	}
	if yes == 0 || yes == len(all) {
		t.Errorf("%d of %d answers are yes: that tests nothing", yes, len(all))
	}
}
