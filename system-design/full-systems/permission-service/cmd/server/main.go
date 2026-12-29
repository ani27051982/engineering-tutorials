// Command server runs the whole permission service: the gateway on one
// public port, and behind it, on random loopback ports, three regions with
// three check servers each and one write server.
//
//	go run ./cmd/server                        # or: make run
//	go run ./cmd/server -lab -logins bin/logins.env
//
// Secrets come from the environment, as "id:hex,id:hex" with the signing key
// first: PERMISSION_LOGIN_KEYS, PERMISSION_TOKEN_KEYS and PERMISSION_HOP_KEYS.
// What is not set is random and ends with the process. The store is in memory
// and ends with it as well, so freshness tokens never outlive the process,
// whatever keys are set: each start gives the store a new name.
//
// Author: Animesh Kumar Dubey
package main

import (
	"context"
	"encoding/hex"
	"errors"
	"flag"
	"fmt"
	"io"
	"io/fs"
	"log/slog"
	"net"
	"os"
	"os/signal"
	"strings"
	"syscall"
	"time"

	ps "tutorials/system-design/full-systems/permission-service"
)

// options are the command line.
type options struct {
	addr, logins, schema string
	rounding, ttl        time.Duration
	lab, quiet, empty    bool
}

func main() {
	var o options
	flag.StringVar(&o.addr, "addr", "127.0.0.1:18155", "public address of the gateway")
	flag.StringVar(&o.logins, "logins", "", "write a login token for every app to this file, readable by you only")
	flag.StringVar(&o.schema, "schema", "", "schema file (the lesson's schema if empty)")
	flag.DurationVar(&o.rounding, "rounding", 5*time.Second, "how long checks without a newer token share one version")
	flag.DurationVar(&o.ttl, "login-ttl", time.Hour, "lifetime of the tokens in -logins")
	flag.BoolVar(&o.lab, "lab", false, "let the operator app break things with POST /v1/lab")
	flag.BoolVar(&o.quiet, "quiet", false, "write no request log and no decision log")
	flag.BoolVar(&o.empty, "empty", false, "start without the example's tuples")
	flag.Parse()
	if err := run(o); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

// example is a small company to try things on.
var example = []string{
	"group:eng#member@group:backend#member", "group:backend#member@user:bob", "group:backend#member@user:carol",
	"folder:company#viewer@group:eng#member", "folder:plans#parent@folder:company", "doc:roadmap#parent@folder:plans",
	"doc:roadmap#owner@user:alice", "doc:roadmap#banned@user:carol",
}

func configure(o options) (ps.ClusterConfig, error) {
	// The store starts empty, and its versions begin at 1 again. Under the old
	// name, a token from before the restart would soon stand for a version of
	// another history.
	cfg := ps.ClusterConfig{Check: ps.CheckConfig{Rounding: o.rounding}, Lab: o.lab,
		StoreName: "lesson-" + hex.EncodeToString(ps.RandomSecret()[:4])}
	var out io.Writer = os.Stdout
	if o.quiet {
		out = io.Discard
	}
	cfg.Decisions, cfg.Requests = out, slog.New(slog.NewJSONHandler(out, nil))
	if o.schema != "" {
		text, err := os.ReadFile(o.schema)
		if err != nil {
			return cfg, err
		}
		if cfg.Schema, err = ps.ParseSchema(string(text)); err != nil {
			return cfg, err
		}
	}
	for name, ring := range map[string]**ps.KeyRing{"LOGIN": &cfg.LoginKeys, "TOKEN": &cfg.TokenKeys, "HOP": &cfg.HopKeys} {
		var err error
		if *ring, err = ps.ParseKeys(strings.ToLower(name), os.Getenv("PERMISSION_"+name+"_KEYS")); err != nil {
			return cfg, err
		}
	}
	return cfg, nil
}

func writeLogins(c *ps.Cluster, path string, ttl time.Duration) error {
	var b strings.Builder
	for _, a := range ps.DefaultApps() {
		fmt.Fprintf(&b, "%s=%s\n", strings.ToUpper(a.Name), c.Logins.Issue(a.Name, ttl))
	}
	// WriteFile keeps the rights of a file that is already there.
	if err := os.Chmod(path, 0o600); err != nil && !errors.Is(err, fs.ErrNotExist) {
		return err
	}
	return os.WriteFile(path, []byte(b.String()), 0o600)
}

func run(o options) error {
	cfg, err := configure(o)
	if err != nil {
		return err
	}
	c, err := ps.NewCluster(cfg)
	if err != nil {
		return err
	}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	ln, err := net.Listen("tcp", o.addr)
	if err != nil {
		return err
	}
	defer ln.Close()
	if !o.empty {
		var changes []ps.Change
		for _, t := range example {
			changes = append(changes, ps.Change{Add: true, Tuple: ps.MustTuple(t)})
		}
		if _, err := c.Main.Write(ctx, changes, nil); err != nil {
			return err
		}
	}
	if o.logins != "" {
		if err := writeLogins(c, o.logins, o.ttl); err != nil {
			return err
		}
	}
	if err := c.Start(); err != nil {
		return err
	}
	defer c.Stop()
	srv := ps.NewHTTPServer(c.Handler())
	fmt.Printf("permission service on http://%s: %d regions, %d check servers each, rounding %v; GET /health, /metrics\n",
		ln.Addr(), len(c.Regions), len(c.Servers[c.Regions[0].Name]), o.rounding)
	served := make(chan error, 1)
	go func() { served <- srv.Serve(ln) }()
	select {
	case err := <-served:
		return err
	case <-ctx.Done():
	}
	// Longer than the five seconds or so that Shutdown itself gives a new
	// connection for its first request. Clients open such connections ahead of
	// time, and one of them must not turn a clean stop into an error.
	late, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	c.Writer.EndWatches()
	err = srv.Shutdown(late) // waits for open requests, then the servers behind stop
	fmt.Println("stopped")
	return err
}
