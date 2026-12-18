// Command loadtest runs both halves of make load-test:
//
//  1. deterministic simulations on a virtual clock that drive the real code:
//     the viral document (500 editors, 10,000 viewers, 30 s) under five
//     designs, partitioning 2,000 documents over 4, 8 and 16 servers with
//     rebalancing, and OT against the CRDT on the same edit traces. The
//     numbers are the same on every run and are stored in
//     tests/regression/golden/*_simulation.json, checked by a test.
//
//  2. a short real HTTP run: the server on a random loopback port, -clients
//     concurrent clients editing 4 documents through the real protocol (OT
//     and CRDT), with one document moved to another server halfway. It
//     prints req/s and the op round trip (machine dependent) and fails only
//     on errors, a replica that did not converge or metrics that do not add
//     up.
//
//     go run ./cmd/loadtest                 # or: make load-test
//     go run ./cmd/loadtest -http-only -clients 32 -ops 200
//
// Author: Animesh Kumar Dubey
package main

import (
	"flag"
	"fmt"
	"math/rand"
	"os"
	"time"

	collab "tutorials/system-design/full-systems/collaborative-editing"
	"tutorials/system-design/full-systems/collaborative-editing/internal/sim"
)

func main() {
	clients := flag.Int("clients", 16, "concurrent clients in the real HTTP run")
	ops := flag.Int("ops", 100, "operations per client in the real HTTP run")
	httpOnly := flag.Bool("http-only", false, "skip the simulations")
	flag.Parse()
	if !*httpOnly {
		w := sim.DefaultViralWorkload()
		fmt.Println("== 1a. the viral document (virtual clock, same numbers every run)")
		fmt.Printf("workload: %d editors x %.0f edit/s and %.0f cursor moves/s, %d viewers, %.0f s, one-way latency %.0f-%.0f ms; owner cost %.0f us/op + %.0f us/transform + %.0f us/message; log write %.0f ms; lease TTL %.0f ms\n",
			w.Editors, w.EditsPerS, w.CursorsPerS, w.Viewers, w.DurationS, w.MinLatencyMs, w.MaxLatencyMs, w.OpBaseUs, w.TransformUs, w.MsgUs, w.LogMs, w.LeaseTTLMs)
		rows, err := sim.RunViralAll(w, sim.ViralComparison())
		if err != nil {
			fail(err)
		}
		fmt.Print(sim.ViralTable(rows))
		fmt.Println("(lost = acknowledged ops missing from the log after the crash; reload = clients that had seen them and must reload)")
		fmt.Println()
		pw := sim.DefaultPlacementWorkload()
		fmt.Printf("== 1b. partitioning %d documents (Zipf s=%.1f, %.0f ops/s) + one viral document (%.0f ops/s), node capacity %.0f ops/s\n",
			pw.Docs, pw.ZipfS, pw.BackgroundOps, pw.ViralOps, pw.NodeCapacity)
		fmt.Print(sim.PlacementTable(sim.RunPlacementAll(pw)))
		fmt.Println()
		fmt.Println("== 1c. OT vs the RGA CRDT on the same keystroke traces (visible = until every other user has it)")
		cmp, err := sim.RunCompareAll()
		if err != nil {
			fail(err)
		}
		fmt.Print(sim.CompareTable(cmp))
		fmt.Println()
		micro()
		fmt.Println()
	}
	fmt.Printf("== 2. real HTTP run: %d clients, %d edits each on 4 documents (OT + CRDT), 127.0.0.1 (numbers depend on this machine)\n", *clients, *ops)
	res, err := sim.RunHTTP(*clients, *ops)
	if err != nil {
		fail(err)
	}
	fmt.Printf("%d requests in %.2fs: %.0f req/s; op round trip p50 %.2f ms, p95 %.2f ms, p99 %.2f ms; %d OT ops, %d CRDT ops; moved %s\n",
		res.Requests, res.Elapsed.Seconds(), res.RPS, res.P50Ms, res.P95Ms, res.P99Ms, res.OpsSubmitted, res.CRDTOps, res.Moved)
	if err := res.Check(); err != nil {
		fail(err)
	}
	fmt.Println("OK: no failed request, every OT client and every CRDT replica converged to one text per document, and /metrics counts every op")
}

// micro times the two inner loops on this machine (not part of any check).
func micro() {
	rng := rand.New(rand.NewSource(1))
	doc := collab.RandomText(rng, 2000)
	a, b := collab.InsertAt(2000, 700, "x"), collab.InsertAt(2000, 1300, "y")
	const n = 200000
	t0 := time.Now()
	for i := 0; i < n; i++ {
		_, _, _ = collab.Transform(a, b)
	}
	tr := time.Since(t0)
	r := collab.NewReplica("a")
	_, _ = r.InsertString(0, doc)
	remote := collab.NewReplica("b")
	var ops []collab.CRDTOp
	for i := 0; i < 2000; i++ {
		op, _ := remote.Insert(i, 'z')
		ops = append(ops, op)
	}
	t0 = time.Now()
	for _, op := range ops {
		r.Receive(op)
	}
	in := time.Since(t0)
	fmt.Printf("this machine: one Transform of two 3-component ops %.0f ns; one remote RGA insert (integrate: origin lookup + skip) %.0f ns\n",
		float64(tr.Nanoseconds())/n, float64(in.Nanoseconds())/2000)
}

func fail(err error) {
	fmt.Fprintln(os.Stderr, "load test failed:", err)
	os.Exit(1)
}
