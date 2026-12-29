// Command server runs the collaborative editing service: a router in front
// of in-process document servers (n1..nN) that share an op log, a lease
// table and a viewer relay, so you can edit, crash an owner and watch the
// failover with curl.
//
//	go run ./cmd/server                    # or: make run (127.0.0.1:18148)
//	go run ./cmd/server -nodes 4 -lease-ttl 3s
//	go run ./cmd/server -ack-before-log    # the lost-op bug, to see it happen
//
// It starts with one document, "welcome", owned by alice, with bob as
// editor, carol as commenter and dave as viewer (users are the X-User
// header). One JSON log line per request (request id, route, document,
// user, owner node, status, duration). Ctrl-C stops it.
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
	"syscall"
	"time"

	collab "tutorials/system-design/full-systems/collaborative-editing"
)

func main() {
	addr := flag.String("addr", "127.0.0.1:18148", "listen address")
	nodes := flag.Int("nodes", 3, "document servers")
	ttl := flag.Duration("lease-ttl", 2*time.Second, "document lease TTL (failover takes about this long)")
	ackBeforeLog := flag.Bool("ack-before-log", false, "acknowledge before the op log write (the lost-op bug)")
	snapEvery := flag.Int("snapshot-every", 100, "snapshot every N revisions")
	keepLog := flag.Int("keep-log", 1000, "log entries kept before the newest snapshot (offline window)")
	quiet := flag.Bool("quiet", false, "do not log every request")
	flag.Parse()
	if err := run(*addr, *nodes, *ttl, *ackBeforeLog, *snapEvery, *keepLog, *quiet); err != nil {
		fmt.Fprintln(os.Stderr, "server:", err)
		os.Exit(1)
	}
}

func run(addr string, nodes int, ttl time.Duration, ackBeforeLog bool, snapEvery, keepLog int, quiet bool) error {
	logOut := io.Writer(os.Stdout)
	if quiet {
		logOut = io.Discard
	}
	c := collab.NewCluster(collab.ClusterConfig{Nodes: nodes, LeaseTTL: ttl, AckBeforeLog: ackBeforeLog, SnapshotEvery: snapEvery,
		KeepLog: keepLog, PresenceInterval: 100 * time.Millisecond, RoleCacheTTL: 5 * time.Second, Metrics: collab.NewMetrics()})
	if err := c.Create("welcome", "alice", "Hello, world"); err != nil {
		return err
	}
	for user, role := range map[string]collab.Role{"bob": collab.RoleEditor, "carol": collab.RoleCommenter, "dave": collab.RoleViewer} {
		if err := c.Store.SetRole("welcome", user, role); err != nil {
			return err
		}
	}
	srv := collab.NewServer(c, slog.New(slog.NewJSONHandler(logOut, nil)))

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go srv.Run(ctx, 50*time.Millisecond)
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return err
	}
	// The API sets its own deadline for request bodies. ReadTimeout would
	// also end long-polls, which wait longer than any request may take to
	// arrive. WriteTimeout covers the longest wait plus the answer.
	hs := &http.Server{Handler: srv.Handler(), ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 2 * time.Minute,
		WriteTimeout: collab.MaxWait + 15*time.Second, MaxHeaderBytes: 64 << 10}
	fmt.Printf("collaborative editing on http://%s (%d document servers, lease TTL %s, ack-before-log %v); try GET /docs/welcome with X-User: alice\n",
		ln.Addr(), nodes, ttl, ackBeforeLog)
	errc := make(chan error, 1)
	go func() { errc <- hs.Serve(ln) }()
	select {
	case err := <-errc:
		return err
	case <-ctx.Done():
	}
	srv.Stop() // waiting long-polls and streams answer now
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := hs.Shutdown(shutdownCtx); err != nil {
		_ = hs.Close() // a request is still open after 5 s: cut it off
	}
	fmt.Println("bye")
	return nil
}
