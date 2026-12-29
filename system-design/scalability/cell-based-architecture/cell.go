// A cell: a complete copy of the product for a fixed set of customers. It has
// its own servers, its own background worker and its own database, and it
// calls no other cell and nothing that cells share. What it needs to know
// about the rest of the world comes with each signed call.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"fmt"
	"log/slog"
	"net/http"
	"strconv"
	"sync"
	"time"
	"unicode/utf8"
)

// CrashItem is an order that crashes the server which handles it, if the
// cell was started with the lab switch. It stands for the one bad request
// that a real product has somewhere.
const CrashItem = "crash-the-server"

// Defect is what is wrong with a release. The examples and the lab use it.
type Defect struct {
	Every     int           // every n-th order fails (0: none)
	After     time.Duration // only this long after the release was deployed
	Customers []string      // only for these customers (empty: all)
}

func (d Defect) hits(customer string, n int, age time.Duration) bool {
	if d.Every == 0 || n%d.Every != 0 || age < d.After {
		return false
	}
	for _, c := range d.Customers {
		if c == customer {
			return true
		}
	}
	return len(d.Customers) == 0
}

// CellConfig describes one cell.
type CellConfig struct {
	Name    string
	Servers int
	Version string            // of the product, at the start
	Defects map[string]Defect // by version, for the lab
	Lab     bool              // CrashItem works
	Restart time.Duration     // how long a crashed server stays away
	Work    time.Duration     // pause between two rounds of the background worker
}

// Cell is a running cell.
type Cell struct {
	cfg     CellConfig
	clock   Clock
	net     Network
	hop     signer // calls from routers
	control signer // calls from the control plane
	log     *slog.Logger
	DB      *DB
	Health  HealthLog
	urls    []string

	mu       sync.Mutex
	kill     []func() // per server; nil while it is down
	stopped  bool     // the whole cell is down
	version  string
	deployed time.Time
	orders   int
	crashes  int
}

// newCell creates a cell and opens the ports of its servers.
func newCell(cfg CellConfig, clock Clock, net Network, hop, control *KeyRing, log *slog.Logger) (*Cell, error) {
	c := &Cell{cfg: cfg, clock: clock, net: net, hop: signer{hop, clock}, control: signer{control, clock}, log: log,
		DB: NewDB(), kill: make([]func(), cfg.Servers), version: cfg.Version, deployed: clock.Now()}
	for i := 0; i < cfg.Servers; i++ {
		url, kill, err := net.Listen("", c.handler(i))
		if err != nil {
			c.Kill()
			return nil, err
		}
		c.urls, c.kill[i] = append(c.urls, url), kill
	}
	return c, nil
}

// Name returns the cell's name.
func (c *Cell) Name() string { return c.cfg.Name }

// URLs returns the addresses of the cell's servers. They stay the same when
// a server restarts.
func (c *Cell) URLs() []string { return c.urls }

// Crashes returns how often a server of this cell has crashed.
func (c *Cell) Crashes() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.crashes
}

// Version returns the release that the cell runs.
func (c *Cell) Version() string {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.version
}

// work is the background worker. A cell that is down does no work.
func (c *Cell) work(ctx context.Context) {
	every(ctx, c.clock, c.cfg.Work, func() {
		if c.Up() {
			c.DB.Confirm(20)
			c.DB.Trim(keepLog)
		}
	})
}

// keepLog is how many records of the commit log a cell keeps for movers.
const keepLog = 100_000

// Up reports whether the cell is running.
func (c *Cell) Up() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return !c.stopped
}

// Kill stops the whole cell at once, like a power cut: calls break and its
// ports refuse new ones.
func (c *Cell) Kill() {
	c.mu.Lock()
	c.stopped = true
	c.mu.Unlock()
	for i := range c.kill {
		c.killServer(i)
	}
}

func (c *Cell) killServer(i int) bool {
	c.mu.Lock()
	kill := c.kill[i]
	c.kill[i] = nil
	c.mu.Unlock()
	if kill == nil {
		return false
	}
	kill()
	return true
}

// Revive starts a killed cell again. The database recovers from its log.
func (c *Cell) Revive(ctx context.Context) {
	if c.Up() {
		return
	}
	c.DB.Recover()
	c.mu.Lock()
	c.stopped = false
	c.mu.Unlock()
	for i := range c.kill {
		c.startServer(ctx, i)
	}
}

// startServer opens a server's port again at its old address. Another
// program may hold it for a moment, so it tries until it works, or until
// there is nothing left to do.
func (c *Cell) startServer(ctx context.Context, i int) {
	for c.wanted(i) {
		_, kill, err := c.net.Listen(c.urls[i][len("http://"):], c.handler(i))
		if err == nil {
			c.mu.Lock()
			c.kill[i] = kill
			c.mu.Unlock()
			if !c.Up() { // killed in between
				c.killServer(i)
			}
			return
		}
		if c.clock.Sleep(ctx, 50*time.Millisecond) != nil {
			return
		}
	}
}

func (c *Cell) wanted(i int) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return !c.stopped && c.kill[i] == nil
}

// crash is what CrashItem does to server i. Something outside the server
// starts it again after a while, as systemd or Kubernetes would.
func (c *Cell) crash(i int) {
	if !c.killServer(i) {
		return
	}
	c.mu.Lock()
	c.crashes++
	c.mu.Unlock()
	c.log.Error("server crashed", "cell", c.cfg.Name, "server", i)
	c.clock.Go(func() {
		ctx := context.Background()
		_ = c.clock.Sleep(ctx, c.cfg.Restart)
		c.startServer(ctx, i)
	})
}

// broken reports whether the release fails this order.
func (c *Cell) broken(customer string) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.orders++
	return c.cfg.Defects[c.version].hits(customer, c.orders, c.clock.Now().Sub(c.deployed))
}

// orderRequest is the body of POST /v1/orders.
type orderRequest struct {
	Item  string `json:"item"`
	Cents int64  `json:"cents"`
}

// OrderView is an order as a client sees it.
type OrderView struct {
	ID        string `json:"id"`
	Item      string `json:"item"`
	Cents     int64  `json:"cents"`
	Confirmed bool   `json:"confirmed"`
}

func view(o Order) OrderView { return OrderView{o.ID, o.Item, o.Cents, o.Confirmations > 0} }

// maxOrder is the largest body of a product call, here and at the router.
const maxOrder = 16 << 10

// maxCents is the largest amount of one order. Without a limit two orders
// are enough to make a customer's total overflow and turn negative.
const maxCents = 1_000_000_000_000

// handler is server i: the product for the routers, and the control calls.
func (c *Cell) handler(i int) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /v1/orders", c.product(i, c.create))
	mux.HandleFunc("GET /v1/orders", c.product(i, c.list))
	mux.HandleFunc("GET /v1/total", c.product(i, c.total))
	mux.HandleFunc("/v1/", c.product(i, func(Call, *http.Request, []byte) (int, any, error) { return 0, nil, ErrNotFound }))
	c.controlRoutes(mux)
	return mux
}

// errCrash ends a server.
var errCrash = fmt.Errorf("the server crashed")

func (c *Cell) product(i int, f func(Call, *http.Request, []byte) (int, any, error)) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		id := r.Header.Get(headerRequestID)
		body, err := readBody(w, r, maxOrder)
		if err == nil {
			err = c.hop.verify(r, body, c.cfg.Name)
		}
		if err != nil {
			writeError(w, err, "")
			return
		}
		epoch, _ := strconv.ParseUint(r.Header.Get(headerEpoch), 10, 64) // signed, so it is what the router wrote
		call := Call{r.Header.Get(headerCustomer), epoch}
		status, out, err := f(call, r, body)
		if err == errCrash {
			c.Health.Add(c.clock.Now(), call.Customer, 1, 1)
			c.crash(i)
			panic(http.ErrAbortHandler) // the connection breaks without an answer
		}
		if e := ReasonOf(err); err == nil || (e != ErrMoved && e != ErrPaused) {
			failed := 0
			if err != nil && e.Status >= 500 {
				failed = 1
			}
			c.Health.Add(c.clock.Now(), call.Customer, 1, failed)
		}
		if err != nil {
			writeError(w, err, id)
			return
		}
		writeJSON(w, status, out)
	}
}

func (c *Cell) create(call Call, r *http.Request, body []byte) (int, any, error) {
	var q orderRequest
	if err := decode(body, &q); err != nil {
		return 0, nil, err
	}
	key := r.Header.Get(headerClientKey)
	switch {
	case key == "" || len(key) > 100 || !utf8.ValidString(key):
		// A header may hold any bytes, and JSON may not. A mover would carry
		// such a key to the new cell as a different one, and no copy of this
		// customer would ever be equal to the original.
		return 0, nil, fmt.Errorf("%w: an Idempotency-Key header of 1 to 100 bytes of UTF-8 text is needed", ErrBadRequest)
	case q.Item == "" || len(q.Item) > 100 || q.Cents <= 0 || q.Cents > maxCents:
		return 0, nil, fmt.Errorf("%w: item (up to 100 bytes) and a number of cents from 1 to %d are needed", ErrBadRequest, int64(maxCents))
	case c.cfg.Lab && q.Item == CrashItem:
		return 0, nil, errCrash
	case c.broken(call.Customer):
		return 0, nil, fmt.Errorf("%w: defect of release %s", ErrInternal, c.Version())
	}
	o, created, err := c.DB.Create(call, key, q.Item, q.Cents)
	if err != nil {
		return 0, nil, err
	}
	if !created {
		return http.StatusOK, view(o), nil
	}
	return http.StatusCreated, view(o), nil
}

func number(r *http.Request, name string, fallback, least, limit int64) (int64, error) {
	text := r.URL.Query().Get(name)
	if text == "" {
		return fallback, nil
	}
	n, err := strconv.ParseInt(text, 10, 64)
	if err != nil || n < least || n > limit {
		return 0, fmt.Errorf("%w: %s must be a number from %d to %d", ErrBadRequest, name, least, limit)
	}
	return n, nil
}

// OrderList is the answer to GET /v1/orders. Next is what to send as after
// for the following page, or 0.
type OrderList struct {
	Orders []OrderView `json:"orders"`
	Next   int64       `json:"next"`
}

func (c *Cell) list(call Call, r *http.Request, _ []byte) (int, any, error) {
	after, err := number(r, "after", 0, 0, 1<<40)
	if err != nil {
		return 0, nil, err
	}
	limit, err := number(r, "limit", 50, 1, 500)
	if err != nil {
		return 0, nil, err
	}
	orders, err := c.DB.List(call, after, int(limit)+1)
	if err != nil {
		return 0, nil, err
	}
	out := OrderList{Orders: []OrderView{}}
	for i, o := range orders {
		if i == int(limit) {
			out.Next = o.Seq - 1
			break
		}
		out.Orders = append(out.Orders, view(o))
	}
	return http.StatusOK, out, nil
}

// OrderTotal is the answer to GET /v1/total.
type OrderTotal struct {
	Orders  int   `json:"orders"`
	Cents   int64 `json:"cents"`
	Waiting int   `json:"waiting"` // not confirmed yet
}

func (c *Cell) total(call Call, _ *http.Request, _ []byte) (int, any, error) {
	d, err := c.DB.Total(call)
	return http.StatusOK, OrderTotal{d.Orders, d.Cents, d.Queued}, err
}
