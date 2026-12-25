// Command server runs the whole system: the router on one public port, and
// behind it, on random loopback ports, the map store and four cells with
// three servers each.
//
//	go run ./cmd/server                        # or: make run
//	go run ./cmd/server -lab -logins bin/logins.env
//
// Secrets come from the environment, as "id:hex,id:hex" with the signing key
// first: CELLS_LOGIN_KEYS, CELLS_OPERATOR_KEYS, CELLS_HOP_KEYS,
// CELLS_CONTROL_KEYS and CELLS_MAP_KEYS. What is not set is random and ends
// with the process.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	cells "tutorials/system-design/scalability/cell-based-architecture"
)

// options are the command line.
type options struct {
	addr, logins, dir string
	cells             int
	bake              time.Duration
	lab, quiet        bool
}

func main() {
	var o options
	flag.StringVar(&o.addr, "addr", "127.0.0.1:18156", "public address of the router")
	flag.StringVar(&o.logins, "logins", "", "write a login token for every customer and the operator to this file, readable by you only")
	flag.StringVar(&o.dir, "dir", "", "folder for the router's copy of the map (none)")
	flag.IntVar(&o.cells, "cells", 4, "cells at the start")
	flag.DurationVar(&o.bake, "bake", 30*time.Second, "how long a release waits after each wave")
	flag.BoolVar(&o.lab, "lab", false, "let the operator break things, and offer bad releases")
	flag.BoolVar(&o.quiet, "quiet", false, "write no log")
	flag.Parse()
	if err := run(o); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

// customers are placed at the start, with their size in requests per second.
var customers = []struct {
	name string
	size float64
}{{"acme", 120}, {"globex", 100}, {"initech", 80}, {"hooli", 60}, {"umbra", 20}}

// defects are the bad releases that the lab offers.
var defects = map[string]cells.Defect{
	"v2-bad":  {Every: 5},
	"v2-late": {Every: 5, After: time.Minute},
	"v2-acme": {Every: 1, Customers: []string{"acme"}},
}

func configure(o options) (cells.Config, error) {
	var out io.Writer = os.Stdout
	if o.quiet {
		out = io.Discard
	}
	cfg := cells.Config{Cells: o.cells, Dir: o.dir, Lab: o.lab, Log: slog.New(slog.NewJSONHandler(out, nil)),
		Release: cells.ReleaseConfig{Bake: o.bake, Check: max(o.bake/10, 100*time.Millisecond)}}
	if o.lab {
		cfg.Defects = defects
	}
	for name, ring := range map[string]**cells.KeyRing{"LOGIN": &cfg.LoginKeys, "OPERATOR": &cfg.OperatorKeys, "HOP": &cfg.HopKeys,
		"CONTROL": &cfg.ControlKeys, "MAP": &cfg.MapKeys} {
		var err error
		if *ring, err = cells.ParseKeys(strings.ToLower(name), os.Getenv("CELLS_"+name+"_KEYS")); err != nil {
			return cfg, err
		}
	}
	return cfg, nil
}

func run(o options) error {
	cfg, err := configure(o)
	if err != nil {
		return err
	}
	p, err := cells.NewPlatform(cfg)
	if err != nil {
		return err
	}
	defer p.Close()
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", o.addr)
	if err != nil {
		return err
	}
	defer ln.Close()
	var logins strings.Builder
	for _, c := range customers {
		if _, err := p.Placer.Add(ctx, c.name, c.size); err != nil {
			return err
		}
		fmt.Fprintf(&logins, "%s=%s\n", strings.ToUpper(c.name), p.Logins.Issue(c.name, time.Hour))
	}
	fmt.Fprintf(&logins, "OPERATOR=%s\n", p.Operators.Issue("operator", time.Hour))
	if o.logins != "" {
		if err := os.WriteFile(o.logins, []byte(logins.String()), 0o600); err != nil {
			return err
		}
	}
	p.Run()
	router := p.NewRouter("router-1")
	if err := router.Refresh(ctx); err != nil { // the first request must find a map
		return err
	}
	srv := &http.Server{Handler: p.Handler(router), ReadHeaderTimeout: 5 * time.Second}
	fmt.Printf("cell router on http://%s: %d cells, %d customers; GET /health, /metrics\n", ln.Addr(), len(p.CellNames()), len(customers))
	served := make(chan error, 1)
	go func() { served <- srv.Serve(ln) }()
	select {
	case err := <-served:
		return err
	case <-ctx.Done():
	}
	late, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	err = srv.Shutdown(late) // waits for open requests; then the cells stop
	fmt.Println("stopped")
	return err
}
