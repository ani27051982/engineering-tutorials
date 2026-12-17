// A fake downstream service (pricing, stock and recommendations) that the
// HTTP service calls. Each route can be switched to ok, slow or fail at run
// time, so tests, the demo server and the load test can break it on purpose.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"encoding/json"
	"fmt"
	"hash/fnv"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"
)

// Mode is how a downstream route behaves.
type Mode string

// Downstream modes.
const (
	ModeOK   Mode = "ok"   // answers at once
	ModeSlow Mode = "slow" // answers after SlowDelay (or when the caller gives up)
	ModeFail Mode = "fail" // answers 503 at once
)

// Downstream routes.
var DownstreamRoutes = []string{"price", "stock", "recs"}

// Price is the pricing answer.
type Price struct {
	SKU        string `json:"sku"`
	PriceCents int    `json:"price_cents"`
	Version    int    `json:"version"`
}

// Stock is the stock answer. InStock is a pointer so a default answer can
// say "unknown" (null) rather than a misleading false.
type Stock struct {
	SKU      string `json:"sku"`
	InStock  *bool  `json:"in_stock"`
	Quantity int    `json:"quantity"`
	Note     string `json:"note,omitempty"`
}

// Recs is the recommendations answer.
type Recs struct {
	User  string   `json:"user"`
	Items []string `json:"items"`
	Note  string   `json:"note,omitempty"`
}

// Downstream is the fake dependency. It is safe for concurrent use.
type Downstream struct {
	mu        sync.Mutex
	modes     map[string]Mode
	slowDelay time.Duration
	prices    map[string]Price
	calls     map[string]int
}

// NewDownstream creates a healthy downstream whose slow mode waits slowDelay.
func NewDownstream(slowDelay time.Duration) *Downstream {
	return &Downstream{modes: map[string]Mode{}, slowDelay: slowDelay, prices: map[string]Price{}, calls: map[string]int{}}
}

// SetMode switches one route ("price", "stock" or "recs"), or every route
// when route is empty.
func (d *Downstream) SetMode(route string, m Mode) error {
	switch m {
	case ModeOK, ModeSlow, ModeFail:
	default:
		return fmt.Errorf("unknown mode %q (want ok, slow or fail)", m)
	}
	d.mu.Lock()
	defer d.mu.Unlock()
	if route == "" {
		for _, r := range DownstreamRoutes {
			d.modes[r] = m
		}
		return nil
	}
	for _, r := range DownstreamRoutes {
		if r == route {
			d.modes[r] = m
			return nil
		}
	}
	return fmt.Errorf("unknown route %q (want price, stock or recs)", route)
}

// Mode returns the mode of a route.
func (d *Downstream) Mode(route string) Mode {
	d.mu.Lock()
	defer d.mu.Unlock()
	if m, ok := d.modes[route]; ok {
		return m
	}
	return ModeOK
}

// SetPrice changes a price (bumping its version), to show stale fallbacks.
func (d *Downstream) SetPrice(sku string, cents int) {
	d.mu.Lock()
	defer d.mu.Unlock()
	p := d.priceLocked(sku)
	p.PriceCents = cents
	p.Version++
	d.prices[sku] = p
}

func (d *Downstream) priceLocked(sku string) Price {
	if p, ok := d.prices[sku]; ok {
		return p
	}
	return Price{SKU: sku, PriceCents: 1000 + int(hash32(sku)%9000), Version: 1}
}

// Calls returns how many requests a route received (every mode counts).
func (d *Downstream) Calls(route string) int {
	d.mu.Lock()
	defer d.mu.Unlock()
	return d.calls[route]
}

// TotalCalls returns the requests over all routes.
func (d *Downstream) TotalCalls() int {
	d.mu.Lock()
	defer d.mu.Unlock()
	t := 0
	for _, v := range d.calls {
		t += v
	}
	return t
}

func hash32(s string) uint32 {
	h := fnv.New32a()
	_, _ = h.Write([]byte(s))
	return h.Sum32()
}

// Handler serves GET /price/{sku}, /stock/{sku} and /recs/{user}. A sku or
// user starting with "missing" answers 404, the way a real service answers
// for something that does not exist.
func (d *Downstream) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /price/{sku}", d.serve("price", func(id string) any {
		d.mu.Lock()
		defer d.mu.Unlock()
		return d.priceLocked(id)
	}))
	mux.HandleFunc("GET /stock/{sku}", d.serve("stock", func(id string) any {
		q := int(hash32(id) % 50)
		in := q > 0
		return Stock{SKU: id, InStock: &in, Quantity: q}
	}))
	mux.HandleFunc("GET /recs/{user}", d.serve("recs", func(id string) any {
		items := make([]string, 0, 3)
		for i := 0; i < 3; i++ {
			items = append(items, fmt.Sprintf("sku-%d", hash32(fmt.Sprintf("%s/%d", id, i))%1000))
		}
		sort.Strings(items)
		return Recs{User: id, Items: items}
	}))
	return mux
}

func (d *Downstream) serve(route string, body func(id string) any) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		id := r.PathValue("sku")
		if id == "" {
			id = r.PathValue("user")
		}
		d.mu.Lock()
		d.calls[route]++
		mode := d.modes[route]
		delay := d.slowDelay
		d.mu.Unlock()
		switch mode {
		case ModeFail:
			http.Error(w, route+" is failing", http.StatusServiceUnavailable)
			return
		case ModeSlow:
			t := time.NewTimer(delay)
			select {
			case <-t.C:
			case <-r.Context().Done():
				t.Stop()
				return
			}
		}
		if strings.HasPrefix(id, "missing") {
			http.Error(w, "not found", http.StatusNotFound)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(body(id))
	}
}
