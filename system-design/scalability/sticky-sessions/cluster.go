// A whole cluster in one process: N backends on random loopback ports and
// the sticky proxy in front of them. The server binary, the demo, the
// integration tests and the real-HTTP load test all start it, and can kill,
// restart and add backends to watch failover and rebalancing happen.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"context"
	"fmt"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"sort"
	"sync"
	"time"
)

// ClusterConfig configures StartCluster.
type ClusterConfig struct {
	Backends    int    // initial backends b1..bN (default 4)
	Method      string // see MethodNames (default "cookie")
	Bound       float64
	Secret      []byte // cookie signing key (default: a fixed demo key; set a real one in production)
	Replication Replication
	AsyncDelay  time.Duration
	Migrate     bool
	CacheSize   int
	MissDelay   time.Duration
	IdleTimeout time.Duration // a session idle for this long is not active any more (default 30 min)
	MaxSticks   int
	SessionTTL  time.Duration // how long an idle session and its place are kept (default SessionTTL, 24 h)
	MaxSessions int           // see BackendConfig
	Clock       Clock
	Logger      *slog.Logger // proxy and backend logs (default: discarded)
	// TrustForwardedFor: see ProxyConfig (the tests and demo use it to play
	// many clients from one machine).
	TrustForwardedFor bool
	NewSessionID      func() string
	Transport         http.RoundTripper
}

type clusterBackend struct {
	b   *Backend
	srv *httptest.Server
}

// Cluster is a running cluster. Safe for concurrent use.
type Cluster struct {
	cfg   ClusterConfig
	Pool  *Pool
	Proxy *Proxy
	mu    sync.Mutex
	nodes map[string]*clusterBackend
	n     int
}

// StartCluster starts the backends; the proxy is built but not listening
// (serve Proxy.Handler() wherever you like).
func StartCluster(cfg ClusterConfig) (*Cluster, error) {
	if cfg.Backends <= 0 {
		cfg.Backends = 4
	}
	if cfg.Method == "" {
		cfg.Method = "cookie"
	}
	if len(cfg.Secret) == 0 {
		cfg.Secret = []byte("demo key: replace with a secret from your secret store")
	}
	if cfg.IdleTimeout <= 0 {
		cfg.IdleTimeout = 30 * time.Minute
	}
	m, err := NewMethod(cfg.Method, cfg.Bound, NewCookieCodec("k1", cfg.Secret))
	if err != nil {
		return nil, err
	}
	c := &Cluster{cfg: cfg, nodes: map[string]*clusterBackend{}}
	if cfg.SessionTTL <= 0 {
		cfg.SessionTTL = SessionTTL
	}
	c.cfg.SessionTTL = cfg.SessionTTL
	c.Pool = NewPool(cfg.Clock, NewStickTable(cfg.IdleTimeout, cfg.MaxSticks).KeepFor(cfg.SessionTTL))
	c.Proxy, err = NewProxy(ProxyConfig{Method: m, Pool: c.Pool, Clock: cfg.Clock, Logger: cfg.Logger, Migrate: cfg.Migrate,
		TrustForwardedFor: cfg.TrustForwardedFor, NewSessionID: cfg.NewSessionID, Transport: cfg.Transport})
	if err != nil {
		return nil, err
	}
	for i := 0; i < cfg.Backends; i++ {
		c.AddBackend()
	}
	return c, nil
}

func (c *Cluster) startBackend(id string) *clusterBackend {
	b := NewBackend(BackendConfig{ID: id, Peers: c.Pool.URL, Replication: c.cfg.Replication, AsyncDelay: c.cfg.AsyncDelay,
		CacheSize: c.cfg.CacheSize, MissDelay: c.cfg.MissDelay, SessionTTL: c.cfg.SessionTTL, MaxSessions: c.cfg.MaxSessions, Clock: c.cfg.Clock, Logger: c.cfg.Logger})
	return &clusterBackend{b: b, srv: httptest.NewServer(b.Handler())}
}

// AddBackend starts a new backend (b1, b2, ...) and adds it to the pool.
func (c *Cluster) AddBackend() string {
	c.mu.Lock()
	c.n++
	id := fmt.Sprintf("b%d", c.n)
	cb := c.startBackend(id)
	c.nodes[id] = cb
	c.mu.Unlock()
	c.Pool.Add(id, cb.srv.URL)
	return id
}

// Backend returns a running backend (nil if killed).
func (c *Cluster) Backend(id string) *Backend {
	c.mu.Lock()
	defer c.mu.Unlock()
	if cb := c.nodes[id]; cb != nil {
		return cb.b
	}
	return nil
}

// Kill stops a backend abruptly: its listener closes, its connections drop
// and its memory (sessions, cache) is gone. The proxy finds out on the next
// request it sends there, or at the next health check.
func (c *Cluster) Kill(id string) error {
	c.mu.Lock()
	cb := c.nodes[id]
	delete(c.nodes, id)
	c.mu.Unlock()
	if cb == nil {
		return fmt.Errorf("no running backend %q", id)
	}
	_ = cb.srv.Listener.Close() // first, or a request could still get in while the rest closes
	cb.srv.CloseClientConnections()
	cb.b.Close()
	cb.srv.Close()
	// The proxy would notice the broken connections a moment later. Waiting for
	// that here makes the next request see a refused connection every time,
	// and not sometimes a broken one.
	c.Proxy.CloseIdle()
	return nil
}

// Restart starts a killed backend again, empty, on a new port. The pool
// gets the new address; a health check (or MarkUp) brings it back.
func (c *Cluster) Restart(id string) error {
	c.mu.Lock()
	if c.nodes[id] != nil {
		c.mu.Unlock()
		return fmt.Errorf("backend %q is running", id)
	}
	cb := c.startBackend(id)
	c.nodes[id] = cb
	c.mu.Unlock()
	c.Pool.Add(id, cb.srv.URL)
	c.Pool.MarkDown(id)
	return nil
}

// Running returns the ids of running backends, sorted.
func (c *Cluster) Running() []string {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := make([]string, 0, len(c.nodes))
	for id := range c.nodes {
		out = append(out, id)
	}
	sort.Strings(out)
	return out
}

// CheckHealth runs one round of the proxy's health checks and drains.
func (c *Cluster) CheckHealth() []DrainEvent { return c.Proxy.CheckHealth(context.Background()) }

// Close stops every backend.
func (c *Cluster) Close() {
	for _, id := range c.Running() {
		_ = c.Kill(id)
	}
}
