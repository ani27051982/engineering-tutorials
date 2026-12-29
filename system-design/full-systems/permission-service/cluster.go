// The cluster: all regions, servers and the gateway in one process. The
// servers talk HTTP over loopback ports like separate machines would. The
// worked examples and the simulation build the same cluster on a virtual
// clock and call the check servers directly.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"sync"
	"time"
)

// RegionConfig describes one region. The first one of a cluster is the main
// region: it accepts the writes.
type RegionConfig struct {
	Name string
	Lag  time.Duration // replication lag
	RTT  time.Duration // round trip to the main region
}

// DefaultRegions are the three regions of the lesson.
func DefaultRegions() []RegionConfig {
	return []RegionConfig{
		{Name: "us-east"},
		{Name: "eu-west", Lag: time.Second, RTT: 80 * time.Millisecond},
		{Name: "ap-south", Lag: 2 * time.Second, RTT: 190 * time.Millisecond},
	}
}

// DefaultApps are the callers that the lesson registers.
func DefaultApps() []App {
	return []App{
		{Name: "docs", Types: []string{"doc", "folder"}, Write: true, Explain: true, Rate: 1000, Burst: 1000},
		{Name: "directory", Types: []string{"group"}, Write: true, Rate: 100, Burst: 100},
		{Name: "search", Types: []string{"doc"}, Rate: 5000, Burst: 5000},
		{Name: "operator", Lab: true, Rate: 10, Burst: 10},
	}
}

// ClusterConfig configures NewCluster. Zero values get the defaults shown.
type ClusterConfig struct {
	Schema    *Schema        // DefaultSchema
	Clock     Clock          // RealClock
	Regions   []RegionConfig // DefaultRegions
	Servers   int            // check servers per region (3)
	Replicas  int            // copies of the store per region (2)
	Check     CheckConfig
	Apps      []App         // DefaultApps
	Retention time.Duration // of old versions and of the log (5 min)
	Timeout   time.Duration // of one request at the gateway (2 s)
	LoginKeys *KeyRing      // random
	TokenKeys *KeyRing      // random
	HopKeys   *KeyRing      // random
	StoreName string        // part of every freshness token ("lesson"); a new store needs a new one
	Decisions io.Writer     // the decision log (discarded)
	Requests  *slog.Logger  // the gateway's request log (discarded)
	Lab       bool          // serve POST /v1/lab
}

func (c *ClusterConfig) setDefaults() {
	if c.Schema == nil {
		c.Schema = MustSchema(DefaultSchema)
	}
	if c.Clock == nil {
		c.Clock = RealClock()
	}
	if len(c.Regions) == 0 {
		c.Regions = DefaultRegions()
	}
	if len(c.Apps) == 0 {
		c.Apps = DefaultApps()
	}
	if c.Decisions == nil {
		c.Decisions = io.Discard
	}
	if c.Requests == nil {
		c.Requests = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	c.Servers = orDefault(c.Servers, 3)
	c.Replicas = orDefault(c.Replicas, 2)
	c.Retention = orDefault(c.Retention, 5*time.Minute)
	c.Timeout = orDefault(c.Timeout, 2*time.Second)
	c.StoreName = orDefault(c.StoreName, "lesson")
	for purpose, ring := range map[string]**KeyRing{"login": &c.LoginKeys, "freshness": &c.TokenKeys, "hop": &c.HopKeys} {
		if *ring == nil {
			// An empty text always gives a ring with a random key.
			*ring, _ = ParseKeys(purpose, "")
		}
	}
}

// Cluster is the whole service.
type Cluster struct {
	cfg     ClusterConfig
	clock   Clock
	Schema  *Schema
	Main    *Main
	Regions []*Region
	Servers map[string][]*CheckServer // by region; use serversOf while the cluster runs
	Writer  *WriteServer
	Tokens  *FreshnessTokens
	Logins  *Logins
	Log     *DecisionLog
	ring    *Ring
	gateway *Gateway

	mu       sync.Mutex
	running  map[*target]*http.Server
	stopPump chan struct{}
	pumps    sync.WaitGroup
}

// NewCluster builds a cluster. Nothing runs until Start; examples call Pump
// and the servers' methods themselves.
func NewCluster(cfg ClusterConfig) (*Cluster, error) {
	cfg.setDefaults()
	if !validName(cfg.StoreName) {
		return nil, fmt.Errorf("store name %q: only letters, digits and _ - . / can be read back from a token", cfg.StoreName)
	}
	c := &Cluster{cfg: cfg, clock: cfg.Clock, Schema: cfg.Schema, Servers: map[string][]*CheckServer{},
		ring: NewRing(cfg.Servers), running: map[*target]*http.Server{}}
	c.Main = NewMain(cfg.Schema, cfg.Clock, cfg.Retention)
	c.Tokens = NewFreshnessTokens(cfg.TokenKeys, cfg.StoreName)
	c.Logins = NewLogins(cfg.LoginKeys, cfg.Clock)
	c.Log = NewDecisionLog(cfg.Decisions, 1000)
	c.Writer = NewWriteServer(c.Main, cfg.Clock, c.Tokens)
	c.gateway = &Gateway{clock: cfg.Clock, logins: c.Logins, hop: NewHop(cfg.HopKeys, cfg.Clock), apps: map[string]App{},
		regions: map[string]*Region{}, home: cfg.Regions[0].Name, ring: c.ring, checks: map[string][]*target{}, writer: &target{name: "write-server"},
		client: &http.Client{Transport: &http.Transport{MaxIdleConnsPerHost: 64, IdleConnTimeout: idleClient}}, timeout: cfg.Timeout,
		log: cfg.Requests, decisions: c.Log, metrics: c.WriteMetrics, buckets: map[string]*bucket{}, stats: newRequestStats()}
	if cfg.Lab {
		c.gateway.lab = c.Break
	}
	for _, rc := range cfg.Regions {
		if c.gateway.regions[rc.Name] != nil {
			return nil, fmt.Errorf("region %q is listed twice", rc.Name)
		}
		r := NewRegion(rc.Name, c.Main, cfg.Replicas, rc.Lag, rc.RTT)
		r.Home = len(c.Regions) == 0
		c.Regions = append(c.Regions, r)
		c.gateway.regions[rc.Name] = r
		for i := 0; i < cfg.Servers; i++ {
			name := fmt.Sprintf("%s-%d", rc.Name, i)
			c.Servers[rc.Name] = append(c.Servers[rc.Name], NewCheckServer(name, r, cfg.Schema, cfg.Clock, c.Tokens, c.Log, cfg.Check))
			c.gateway.checks[rc.Name] = append(c.gateway.checks[rc.Name], &target{name: name})
		}
	}
	for _, a := range cfg.Apps {
		if !validName(a.Name) {
			return nil, fmt.Errorf("app name %q: only letters, digits and _ - . / can be read back from a login", a.Name)
		}
		for _, t := range a.Types {
			if cfg.Schema.types[t] == nil {
				return nil, fmt.Errorf("app %s uses unknown type %q", a.Name, t)
			}
		}
		a.Rate, a.Burst = orDefault(a.Rate, 1000), orDefault(a.Burst, 1000)
		c.gateway.apps[a.Name] = a
	}
	return c, nil
}

// Region returns the region with that name, or nil.
func (c *Cluster) Region(name string) *Region { return c.gateway.regions[name] }

// Server returns the check server that owns an object in a region.
func (c *Cluster) Server(region string, o Object) *CheckServer {
	return c.Servers[region][c.ring.Order(o.String())[0]]
}

// Check asks the server that owns the object in a region, and the main
// region if that one does not have the version yet. The gateway does the
// same over HTTP; examples and the simulation call this.
func (c *Cluster) Check(ctx context.Context, region string, q CheckRequest) (Decision, error) {
	d, err := c.Server(region, q.Object).Check(ctx, q)
	if err != errBehind {
		return d, err
	}
	if err := c.Region(region).Link.Cross(ctx); err != nil {
		return d, err
	}
	return c.Server(c.Regions[0].Name, q.Object).Check(ctx, q)
}

// ContentCheck runs a content check, which always happens in the main
// region, for an app in another one.
func (c *Cluster) ContentCheck(ctx context.Context, region string, q CheckRequest) (Decision, string, error) {
	if err := c.Region(region).Link.Cross(ctx); err != nil {
		return Decision{}, "", err
	}
	d, err := c.Server(c.Regions[0].Name, q.Object).ContentCheck(ctx, q)
	if err != nil || !d.Allowed {
		return d, "", err
	}
	return d, c.Tokens.Issue(d.snap), nil
}

// serversOf returns a region's check servers. Revive may replace one at any
// time, so what runs next to it must not read the map directly.
func (c *Cluster) serversOf(region string) []*CheckServer {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([]*CheckServer(nil), c.Servers[region]...)
}

// Pump lets every region apply the commits that have reached it, and cleans
// up old versions.
func (c *Cluster) Pump() {
	c.Main.Clean()
	for _, r := range c.Regions {
		r.Pump()
	}
}

// Failovers returns how many calls went to the next check server on the ring
// because the first did not answer.
func (c *Cluster) Failovers() int64 { return c.gateway.failovers.Load() }

// Handler returns the public HTTP handler, the gateway.
func (c *Cluster) Handler() http.Handler { return c.gateway.Handler() }

const pumpEvery = 5 * time.Millisecond

// Start opens a loopback port for every check server and for the write
// server, and lets the replicas follow the log in the background.
func (c *Cluster) Start() error {
	c.Pump()
	err := c.listen(c.gateway.writer, c.Writer.Handler(c.verifier(c.gateway.writer)))
	for _, r := range c.Regions {
		for i := range c.Servers[r.Name] {
			err = errors.Join(err, c.Revive(r.Name, i))
		}
	}
	if err != nil {
		return err
	}
	c.stopPump = make(chan struct{})
	c.pumps.Add(1)
	go func() {
		defer c.pumps.Done()
		t := time.NewTicker(pumpEvery)
		defer t.Stop()
		for {
			select {
			case <-t.C:
				c.Pump()
			case <-c.stopPump:
				return
			}
		}
	}()
	return nil
}

func (c *Cluster) listen(t *target, h http.Handler) error {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return err
	}
	srv := NewHTTPServer(h)
	url := "http://" + ln.Addr().String()
	t.url.Store(&url)
	c.mu.Lock()
	c.running[t] = srv
	c.mu.Unlock()
	go func() {
		if err := srv.Serve(ln); !errors.Is(err, http.ErrServerClosed) {
			c.cfg.Requests.Error("server stopped", "url", url, "error", err)
		}
	}()
	return nil
}

// Stop ends the background work and closes the servers.
func (c *Cluster) Stop() {
	close(c.stopPump)
	c.pumps.Wait()
	c.mu.Lock()
	defer c.mu.Unlock()
	for t, srv := range c.running {
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		if srv.Shutdown(ctx) != nil {
			_ = srv.Close()
		}
		cancel()
		delete(c.running, t)
	}
	c.gateway.client.CloseIdleConnections()
}

// Kill stops one check server at once, like a crash: open calls break and
// its port refuses new ones.
func (c *Cluster) Kill(region string, i int) error {
	t, err := c.target(region, i)
	if err != nil {
		return err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if srv := c.running[t]; srv != nil {
		delete(c.running, t)
		return srv.Close()
	}
	return nil
}

func (c *Cluster) target(region string, i int) (*target, error) {
	if targets := c.gateway.checks[region]; i >= 0 && i < len(targets) {
		return targets[i], nil
	}
	return nil, fmt.Errorf("%w: no check server %d in region %q", ErrBadRequest, i, region)
}

// Revive starts a check server again, with an empty cache like any new
// process.
func (c *Cluster) Revive(region string, i int) error {
	if err := c.Kill(region, i); err != nil {
		return err
	}
	t := c.gateway.checks[region][i]
	c.mu.Lock()
	old := c.Servers[region][i]
	s := NewCheckServer(old.Name, old.region, c.Schema, c.clock, c.Tokens, c.Log, c.cfg.Check)
	c.Servers[region][i] = s
	c.mu.Unlock()
	return c.listen(t, s.Handler(c.verifier(t)))
}

// verifier accepts the calls that the gateway signs for t.
func (c *Cluster) verifier(t *target) *Hop {
	h := NewHop(c.cfg.HopKeys, c.clock)
	h.Name = t.name
	return h
}

// Break carries out one LabRequest.
func (c *Cluster) Break(q LabRequest) error {
	r := c.Region(q.Region)
	store := func(f Fault) {
		c.Main.SetFault(f)
		for _, r := range c.Regions {
			for _, x := range r.Replicas {
				x.SetFault(f)
			}
		}
	}
	switch {
	case q.Do == "store-down":
		store(FaultDown)
	case q.Do == "store-hang":
		store(FaultHang)
	case q.Do == "store-up":
		store(FaultNone)
	case q.Do == "lose-log":
		c.Main.TrimLog(c.Main.tuples.Head())
	case q.Do == "kill":
		return c.Kill(q.Region, q.Server)
	case q.Do == "revive":
		return c.Revive(q.Region, q.Server)
	case r == nil:
		return fmt.Errorf("%w: unknown action %q or region %q", ErrBadRequest, q.Do, q.Region)
	case q.Do == "cut":
		r.Link.SetCut(true)
	case q.Do == "repair":
		r.Link.SetCut(false)
	case q.Do == "index-stop":
		r.Index.Stop()
	case q.Do == "index-start":
		r.Index.Start()
	default:
		return fmt.Errorf("%w: unknown action %q", ErrBadRequest, q.Do)
	}
	return nil
}
