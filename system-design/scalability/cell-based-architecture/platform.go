// The platform puts all parts together in one process: the map store, the
// cells, the routers, a mover that also sweeps, the placement and the
// release controller. The parts talk HTTP through a Network, like separate
// machines would. Only the operator's calls (POST /ops/...) reach into the
// platform directly.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
)

// Config configures NewPlatform. Zero values get the defaults shown.
type Config struct {
	Clock   Clock   // RealClock
	Network Network // Loopback
	Cells   int     // at the start (4)
	Servers int     // per cell (3)
	MaxSize float64 // tested limit of a cell in requests/s (300)
	Dir     string  // folder for the routers' copies of the map (none)
	Router  RouterConfig
	Mover   MoverConfig
	Release ReleaseConfig
	Lease   time.Duration     // a silent mover may be replaced after this (3 s)
	Safety  time.Duration     // rows of a customer that has left are kept (1 h)
	Sweep   time.Duration     // between two looks for abandoned moves (1 s)
	Restart time.Duration     // until a crashed server is back (2 s)
	Work    time.Duration     // pause of a cell's background worker (50 ms)
	Version string            // the product's first release ("v1")
	Defects map[string]Defect // what is wrong with releases, for the lab
	Lab     bool              // the operator may break things, CrashItem works
	Log     *slog.Logger      // (discarded)
	NewID   func() string     // request ids (random)

	LoginKeys    *KeyRing // logins of customers (random)
	OperatorKeys *KeyRing // logins of the operator (random)
	HopKeys      *KeyRing // router to cell and map store (random)
	ControlKeys  *KeyRing // control plane to cell and map store (random)
	MapKeys      *KeyRing // signature of the map (random)
}

func (c Config) withDefaults() Config {
	if c.Clock == nil {
		c.Clock = RealClock()
	}
	if c.Network == nil {
		c.Network = Loopback()
	}
	if c.Log == nil {
		c.Log = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	if c.NewID == nil {
		c.NewID = requestID
	}
	c.Cells, c.Servers, c.MaxSize = orDefault(c.Cells, 4), orDefault(c.Servers, 3), orDefault(c.MaxSize, 300)
	c.Lease, c.Safety, c.Sweep = orDefault(c.Lease, 3*time.Second), orDefault(c.Safety, time.Hour), orDefault(c.Sweep, time.Second)
	c.Restart, c.Work, c.Version = orDefault(c.Restart, 2*time.Second), orDefault(c.Work, 50*time.Millisecond), orDefault(c.Version, "v1")
	for purpose, ring := range map[string]**KeyRing{"login": &c.LoginKeys, "operator": &c.OperatorKeys, "hop": &c.HopKeys, "control": &c.ControlKeys, "map": &c.MapKeys} {
		if *ring == nil {
			*ring = randomKeys(purpose)
		}
	}
	return c
}

// Platform is the whole system.
type Platform struct {
	cfg       Config
	clock     Clock
	Store     *MapStore
	Logins    *Logins
	Operators *Logins
	Mover     *Mover
	Placer    *Placer
	ctx       context.Context
	cancel    context.CancelFunc
	tasks     sync.WaitGroup

	mu        sync.Mutex
	cells     map[string]*Cell
	storeURL  string
	storeKill func()
	release   *Release
	planning  bool   // a release is being planned, and release is still the last one
	version   string // for new cells: the last release that went through
}

// NewPlatform starts the map store and the cells. Call Run for the
// background work and NewRouter for a public door.
func NewPlatform(cfg Config) (*Platform, error) {
	cfg = cfg.withDefaults()
	p := &Platform{cfg: cfg, clock: cfg.Clock, cells: map[string]*Cell{}, version: cfg.Version}
	p.ctx, p.cancel = context.WithCancel(context.Background())
	p.Store = NewMapStore(cfg.Clock, cfg.MapKeys, cfg.Lease, cfg.Safety)
	p.Logins, p.Operators = NewLogins(cfg.LoginKeys, cfg.Clock), NewLogins(cfg.OperatorKeys, cfg.Clock)
	p.Mover = p.NewMover("mover-1", cfg.Mover)
	p.Placer = &Placer{clock: cfg.Clock, store: p.storeCaller(cfg.ControlKeys), cells: signer{cfg.ControlKeys, cfg.Clock}, net: cfg.Network,
		count: func() int { return len(p.CellNames()) }, grow: p.grow}
	if err := p.StartStore(); err != nil {
		return nil, err
	}
	for i := 0; i < cfg.Cells; i++ {
		if err := p.AddCell(); err != nil {
			p.Stop()
			return nil, err
		}
	}
	return p, nil
}

func (p *Platform) storeCaller(ring *KeyRing) caller {
	return caller{signer: signer{ring, p.clock}, to: storeName, transport: p.cfg.Network, timeout: time.Second,
		urls: func() []string {
			p.mu.Lock()
			defer p.mu.Unlock()
			return []string{p.storeURL}
		}}
}

// NewMover creates another mover. The journal keeps them apart.
func (p *Platform) NewMover(name string, cfg MoverConfig) *Mover {
	return &Mover{Name: name, cfg: cfg.withDefaults(), clock: p.clock, log: p.cfg.Log, store: p.storeCaller(p.cfg.ControlKeys),
		cells: signer{p.cfg.ControlKeys, p.clock}, net: p.cfg.Network}
}

// background runs f until the platform stops.
func (p *Platform) background(f func(ctx context.Context)) {
	p.tasks.Add(1)
	p.clock.Go(func() {
		defer p.tasks.Done()
		f(p.ctx)
	})
}

// AddCell starts one more cell with the next free name and tells the map
// store. While a release is running, a new cell gets the version before it;
// starting the same release again then takes care of that cell.
func (p *Platform) AddCell() error {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.addCell()
}

// grow adds a cell if there are still only known ones. Several sign-ups may
// find all cells full at the same moment, and one new cell is enough.
func (p *Platform) grow(known int) error {
	p.mu.Lock()
	defer p.mu.Unlock()
	if len(p.cells) > known {
		return nil
	}
	return p.addCell()
}

// addCell needs the lock.
func (p *Platform) addCell() error {
	name := fmt.Sprintf("cell-%d", len(p.cells)+1)
	c, err := newCell(CellConfig{Name: name, Servers: p.cfg.Servers, Version: p.version, Defects: p.cfg.Defects, Lab: p.cfg.Lab,
		Restart: p.cfg.Restart, Work: p.cfg.Work}, p.clock, p.cfg.Network, p.cfg.HopKeys, p.cfg.ControlKeys, p.cfg.Log)
	if err != nil {
		return err
	}
	p.cells[name] = c
	p.background(c.work)
	p.Store.AddCell(name, c.URLs(), p.cfg.MaxSize)
	return nil
}

// Cell returns a cell by name, or nil.
func (p *Platform) Cell(name string) *Cell {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.cells[name]
}

// CellNames lists the cells.
func (p *Platform) CellNames() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	names := make([]string, 0, len(p.cells))
	for n := range p.cells {
		names = append(names, n)
	}
	sort.Strings(names)
	return names
}

// StartStore opens the map store's port, at its old address if it had one.
func (p *Platform) StartStore() error {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.storeKill != nil {
		return nil
	}
	url, kill, err := p.cfg.Network.Listen(strings.TrimPrefix(p.storeURL, "http://"), p.Store.handler(signer{p.cfg.HopKeys, p.clock}, signer{p.cfg.ControlKeys, p.clock}))
	if err != nil {
		return err
	}
	p.storeURL, p.storeKill = url, kill
	return nil
}

// StopStore closes the map store's port. What it knows survives, as on disk.
func (p *Platform) StopStore() {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.storeKill != nil {
		p.storeKill()
		p.storeKill = nil
	}
}

// NewRouter creates a router with its own copy of the map, and keeps the map
// fresh until the platform stops. A router with the same name starts from
// the copy that the last one has left on disk.
func (p *Platform) NewRouter(name string) *Router {
	path := ""
	if p.cfg.Dir != "" {
		path = filepath.Join(p.cfg.Dir, name+".map")
	}
	cfg := p.cfg.Router.withDefaults()
	r := &Router{cfg: cfg, clock: p.clock, net: p.cfg.Network, logins: p.Logins, hop: signer{p.cfg.HopKeys, p.clock},
		store: p.storeCaller(p.cfg.HopKeys), Maps: NewMapCache(p.cfg.MapKeys, path),
		limit: &limiter{clock: p.clock, rate: cfg.Rate, burst: cfg.Burst, buckets: map[string]*bucket{}}, log: p.cfg.Log.With("router", name),
		newID: p.cfg.NewID, breakers: map[string]*breaker{}, stats: newRequestStats()}
	p.background(r.poll)
	return r
}

// Run starts the sweeper, which finishes abandoned moves and deletes the
// rows of customers that have left. Moves that keep a customer waiting have a
// task of their own.
func (p *Platform) Run() {
	for _, waiting := range []bool{true, false} {
		p.background(func(ctx context.Context) {
			every(ctx, p.clock, p.cfg.Sweep, func() {
				if _, err := p.Mover.sweep(ctx, waiting); err != nil && ctx.Err() == nil {
					p.cfg.Log.Warn("sweep", "error", err)
				}
			})
		})
	}
}

// Stop ends the background work and closes every port.
func (p *Platform) Stop() {
	p.cancel()
	p.StopStore()
	for _, name := range p.CellNames() {
		p.Cell(name).Kill()
	}
}

// Close is Stop, and waits for the background work. On a virtual clock, use
// Stop and let the clock run out.
func (p *Platform) Close() {
	p.Stop()
	p.tasks.Wait()
}

// fleet lets the release controller work on the platform's cells.
type fleet struct{ p *Platform }

func (f fleet) Sizes(ctx context.Context) (map[string]int, error) {
	list, err := controlCall[[]CellStatus](ctx, f.p.storeCaller(f.p.cfg.ControlKeys), "cells", storeCall{})
	out := map[string]int{}
	for _, c := range list {
		out[c.Name] = c.Customers
	}
	return out, err
}

func (f fleet) caller(cell string) caller {
	return caller{signer: signer{f.p.cfg.ControlKeys, f.p.clock}, to: cell, urls: f.p.Cell(cell).URLs, transport: f.p.cfg.Network, timeout: time.Second}
}

func (f fleet) Deploy(ctx context.Context, cell, version string) error {
	_, err := controlCall[nothing](ctx, f.caller(cell), "deploy", deployment{version})
	return err
}

func (f fleet) Health(ctx context.Context, cell string, since time.Time) (Health, error) {
	return controlCall[Health](ctx, f.caller(cell), "health", healthQuery{since})
}

// StartRelease plans a release and carries it out in the background. There
// is one release at a time.
func (p *Platform) StartRelease(version string) error {
	if !name.MatchString(version) {
		return fmt.Errorf("%w: bad version", ErrBadRequest)
	}
	p.mu.Lock()
	busy := p.planning || p.release != nil && !p.release.isOver()
	p.planning = p.planning || !busy
	p.mu.Unlock()
	if busy {
		return fmt.Errorf("%w: a release is running", ErrState)
	}
	// The plan asks every cell, and the lock is free meanwhile. planning keeps
	// the place.
	r, err := NewRelease(p.ctx, p.clock, fleet{p}, version, p.cfg.Release)
	p.mu.Lock()
	p.planning = false
	if err == nil {
		p.release = r
	}
	p.mu.Unlock()
	if err != nil {
		return err
	}
	p.background(func(ctx context.Context) {
		err := r.Run(ctx)
		if err == nil && !r.Failed() {
			p.mu.Lock()
			p.version = version
			p.mu.Unlock()
		}
		p.cfg.Log.Info("release over", "version", version, "taken_back", r.Failed(), "error", err)
	})
	return nil
}

// opsRequest is the body of the operator's calls.
type opsRequest struct {
	Customer string  `json:"customer"`
	Size     float64 `json:"size"`
	Cell     string  `json:"cell"`
	Version  string  `json:"version"`
}

// SignUp is the answer to POST /ops/customer.
type SignUp struct {
	Entry
	Login string `json:"login"`
}

// loginTTL is how long a customer's login token is valid.
const loginTTL = time.Hour

// Handler returns the public handler: the router, and behind the operator's
// login the calls that run and, in the lab, break the system.
func (p *Platform) Handler(r *Router) http.Handler {
	mux := http.NewServeMux()
	mux.Handle("/", r)
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		r.WriteMetrics(w)
		p.WriteMetrics(w)
	})
	mux.HandleFunc("POST /ops/{do}", func(w http.ResponseWriter, req *http.Request) {
		id, do := p.cfg.NewID(), req.PathValue("do")
		token, _ := strings.CutPrefix(req.Header.Get("Authorization"), "Bearer ")
		who, err := p.Operators.Open(token)
		var body []byte
		if err == nil {
			body, err = readBody(w, req, maxOrder)
		}
		var q opsRequest
		if err == nil && len(body) > 0 {
			err = decode(body, &q)
		}
		var out any
		if err == nil {
			out, err = p.operate(req.Context(), do, q)
		}
		status, reason := http.StatusOK, ""
		if err != nil {
			status, reason = ReasonOf(err).Status, ReasonOf(err).Reason
		}
		p.cfg.Log.Info("operator", "request_id", id, "operator", who, "do", do, "customer", q.Customer, "cell", q.Cell, "version", q.Version,
			"status", status, "reason", reason, "error", err)
		w.Header().Set(headerRequestID, id)
		if err != nil {
			writeError(w, err, id)
			return
		}
		writeJSON(w, http.StatusOK, out)
	})
	return mux
}

func (p *Platform) operate(ctx context.Context, do string, q opsRequest) (any, error) {
	ok := map[string]string{"status": "ok"}
	switch do {
	case "customer":
		e, err := p.Placer.Add(ctx, q.Customer, q.Size)
		return SignUp{e, p.Logins.Issue(q.Customer, loginTTL)}, err
	case "move":
		// Not ctx: an operator who presses Ctrl-C must not stop the mover while
		// the customer is fenced.
		return p.Mover.Move(p.ctx, q.Customer, q.Cell)
	case "release":
		return ok, p.StartRelease(q.Version)
	case "state":
		return p.Overview(), nil
	}
	if !p.cfg.Lab {
		return nil, ErrNotFound
	}
	c := p.Cell(q.Cell)
	switch {
	case do == "store-down":
		p.StopStore()
	case do == "store-up":
		return ok, p.StartStore()
	case c == nil || (do != "kill" && do != "revive"):
		return nil, fmt.Errorf("%w: unknown action %q or cell %q", ErrBadRequest, do, q.Cell)
	case do == "kill":
		c.Kill()
	default:
		c.Revive(p.ctx)
	}
	return ok, nil
}

// Overview is what the operator sees.
type Overview struct {
	Cells   []CellState    `json:"cells"`
	Moves   []Move         `json:"moves"`
	Release []ReleaseEvent `json:"release"`
}

// CellState describes one cell.
type CellState struct {
	CellStatus
	Version string `json:"version"`
	Up      bool   `json:"up"`
	Crashes int    `json:"crashes"`
}

// Overview returns the state of the whole system.
func (p *Platform) Overview() Overview {
	out := Overview{Moves: p.Store.Moves(), Release: []ReleaseEvent{}}
	for _, s := range p.Store.Cells() {
		c := p.Cell(s.Name)
		out.Cells = append(out.Cells, CellState{s, c.Version(), c.Up(), c.Crashes()})
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.release != nil {
		out.Release = p.release.Events()
	}
	return out
}

// WriteMetrics writes what the cells and the map store know.
func (p *Platform) WriteMetrics(w io.Writer) {
	customers, used, limit, up, crashes := samples{}, samples{}, samples{}, samples{}, samples{}
	for _, s := range p.Overview().Cells {
		at := label("cell", s.Name)
		used[at], limit[at], crashes[at] = s.Used, s.Max, float64(s.Crashes)
		up[label("cell", s.Name, "version", s.Version)] = 0
		if s.Up {
			up[label("cell", s.Name, "version", s.Version)] = 1
		}
		states, _ := p.Cell(s.Name).DB.Sizes()
		for state, n := range states {
			customers[label("cell", s.Name, "state", string(state))] = float64(n)
		}
	}
	moves := samples{}
	for _, m := range p.Store.Moves() {
		moves[label("state", string(m.State))]++
	}
	writeMetric(w, "cell_customers", "gauge", "Customers by cell and state; only active ones are served.", customers)
	writeMetric(w, "cell_used", "gauge", "Requests per second promised to customers of the cell.", used)
	writeMetric(w, "cell_max", "gauge", "Tested maximum of the cell.", limit)
	writeMetric(w, "cell_up", "gauge", "1 while the cell runs, with its release.", up)
	writeMetric(w, "cell_server_crashes_total", "counter", "Servers that crashed.", crashes)
	writeMetric(w, "moves_open", "gauge", "Moves in the journal that are not finished, by state.", moves)
}
