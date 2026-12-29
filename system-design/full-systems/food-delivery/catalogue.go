// Restaurant catalogue: restaurants, menus, a geo index (city -> cell ->
// restaurants) and an inverted index (cuisine and dish words -> restaurants)
// for "biryani near me". Search reads candidates from the cells around the
// customer, keeps the ones that are open and whose serviceability radius
// covers the customer, and ranks them.
//
// The catalogue changes rarely (menus, hours) and is read on every page
// view, so it is the read-optimised, eventually consistent side of the
// system: pages are served from MenuCache, and availability shown on a
// cached page may be stale. The order path never trusts it: limited items
// are reserved in Inventory at order time.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"sort"
	"strings"
	"sync"
	"time"
)

// Money is an amount in paise (1/100 of a rupee). Integer minor units keep
// totals exact.
type Money int64

// MenuItem is one dish on a menu. Limited items (a daily special with a
// fixed number of portions) have Stock > 0 and are reserved per order.
type MenuItem struct {
	ID    string `json:"id"`
	Name  string `json:"name"`
	Price Money  `json:"price_paise"`
	Veg   bool   `json:"veg"`
	Stock int    `json:"limited_stock,omitempty"`
}

// Restaurant is one restaurant with its menu and serviceability.
type Restaurant struct {
	ID       string     `json:"id"`
	Name     string     `json:"name"`
	City     string     `json:"city"`
	Loc      Point      `json:"location"`
	Cuisines []string   `json:"cuisines"`
	OpenMin  int        `json:"open_minute"`  // minutes after local midnight
	CloseMin int        `json:"close_minute"` // may be past midnight (> 1440 wraps)
	RadiusKm float64    `json:"radius_km"`
	PrepMin  float64    `json:"prep_minutes"` // declared average preparation time
	Rating   float64    `json:"rating"`
	Menu     []MenuItem `json:"menu"`
	Cell     string     `json:"cell"`
}

// OpenAt reports whether the restaurant is open at t (local time).
func (r *Restaurant) OpenAt(t time.Time) bool {
	m := MinuteOfDay(t)
	if r.CloseMin <= 1440 {
		return m >= r.OpenMin && m < r.CloseMin
	}
	return m >= r.OpenMin || m < r.CloseMin-1440
}

// Item returns a menu item by id.
func (r *Restaurant) Item(id string) (MenuItem, bool) {
	for _, it := range r.Menu {
		if it.ID == id {
			return it, true
		}
	}
	return MenuItem{}, false
}

// Errors returned by the catalogue and the order path.
var (
	ErrNotFound       = errors.New("not found")
	ErrClosed         = errors.New("restaurant is closed")
	ErrNotServiceable = errors.New("address is outside the restaurant's delivery radius")
	ErrBadCart        = errors.New("empty cart, unknown item or quantity outside 1 to 20")
)

// Catalogue holds every restaurant with a geo index and a word index.
type Catalogue struct {
	mu     sync.RWMutex
	byID   map[string]*Restaurant
	byCell map[string]map[string][]string // city -> cell -> restaurant ids
	words  map[string]map[string]bool     // word -> restaurant ids
	MaxKm  float64                        // largest serviceability radius searched
}

// NewCatalogue creates an empty catalogue that searches up to maxKm.
func NewCatalogue(maxKm float64) *Catalogue {
	return &Catalogue{byID: map[string]*Restaurant{}, byCell: map[string]map[string][]string{},
		words: map[string]map[string]bool{}, MaxKm: maxKm}
}

// Add indexes a restaurant (or replaces one with the same id).
func (c *Catalogue) Add(r Restaurant) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if old, ok := c.byID[r.ID]; ok {
		c.unindexLocked(old)
	}
	r.Cell = Cell(r.Loc)
	rr := r
	c.byID[r.ID] = &rr
	if c.byCell[r.City] == nil {
		c.byCell[r.City] = map[string][]string{}
	}
	c.byCell[r.City][r.Cell] = append(c.byCell[r.City][r.Cell], r.ID)
	for _, w := range r.words() {
		if c.words[w] == nil {
			c.words[w] = map[string]bool{}
		}
		c.words[w][r.ID] = true
	}
}

// unindexLocked takes a restaurant out of the cell and word indexes, so that
// replacing it neither lists it twice nor finds dishes it no longer serves.
func (c *Catalogue) unindexLocked(r *Restaurant) {
	var keep []string
	for _, id := range c.byCell[r.City][r.Cell] {
		if id != r.ID {
			keep = append(keep, id)
		}
	}
	c.byCell[r.City][r.Cell] = keep
	for _, w := range r.words() {
		delete(c.words[w], r.ID)
	}
}

func (r *Restaurant) words() []string {
	var out []string
	add := func(s string) { out = append(out, tokens(s)...) }
	add(r.Name)
	for _, cu := range r.Cuisines {
		add(cu)
	}
	for _, it := range r.Menu {
		add(it.Name)
	}
	return out
}

func tokens(s string) []string {
	return strings.FieldsFunc(strings.ToLower(s), func(r rune) bool {
		return !(r >= 'a' && r <= 'z' || r >= '0' && r <= '9')
	})
}

// Get returns a copy of a restaurant.
func (c *Catalogue) Get(id string) (Restaurant, error) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	r, ok := c.byID[id]
	if !ok {
		return Restaurant{}, ErrNotFound
	}
	return *r, nil
}

// ref returns the stored restaurant (read only) without copying the menu.
func (c *Catalogue) ref(id string) (*Restaurant, bool) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	r, ok := c.byID[id]
	return r, ok
}

// IDs returns every restaurant id of a city, sorted.
func (c *Catalogue) IDs(city string) []string {
	c.mu.RLock()
	defer c.mu.RUnlock()
	var out []string
	for id, r := range c.byID {
		if r.City == city {
			out = append(out, id)
		}
	}
	sort.Strings(out)
	return out
}

// SearchResult is one restaurant in a search answer.
type SearchResult struct {
	ID         string   `json:"id"`
	Name       string   `json:"name"`
	Cuisines   []string `json:"cuisines"`
	DistanceKm float64  `json:"distance_km"`
	Rating     float64  `json:"rating"`
	ETAMin     float64  `json:"eta_minutes"`
	Matched    []string `json:"matched_dishes,omitempty"`
}

// SearchStats says how much work a search did (used by the latency model).
type SearchStats struct {
	CellsScanned int `json:"cells_scanned"`
	Candidates   int `json:"candidates"`
	OutOfRadius  int `json:"out_of_radius"`
	Closed       int `json:"closed"`
	NoMatch      int `json:"no_match"`
	Returned     int `json:"returned"`
}

// Search finds open restaurants that deliver to p and match the query words
// (all words must match a cuisine, the name or a dish). An empty query
// matches everything. Ranking: rating minus distance, then id.
func (c *Catalogue) Search(city string, p Point, query string, now time.Time, limit int, eta *ETAModel) ([]SearchResult, SearchStats) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	var st SearchStats
	q := tokens(query)
	cells := CellsWithin(p, c.MaxKm)
	st.CellsScanned = len(cells)
	var res []SearchResult
	for _, cell := range cells {
		for _, id := range c.byCell[city][cell] {
			r := c.byID[id]
			st.Candidates++
			d := DistanceKm(p, r.Loc)
			if d > r.RadiusKm {
				st.OutOfRadius++
				continue
			}
			if !r.OpenAt(now) {
				st.Closed++
				continue
			}
			ok := true
			for _, w := range q {
				if !c.words[w][id] {
					ok = false
					break
				}
			}
			if !ok {
				st.NoMatch++
				continue
			}
			var matched []string
			if len(q) > 0 {
				for _, it := range r.Menu {
					if containsAll(tokens(it.Name), q) {
						matched = append(matched, it.Name)
					}
				}
			}
			prep := r.PrepMin
			if eta != nil {
				prep = eta.PrepEstimate(r)
			}
			res = append(res, SearchResult{ID: id, Name: r.Name, Cuisines: r.Cuisines, DistanceKm: round2(d),
				Rating: r.Rating, ETAMin: round1(prep + TravelMinutes(r.Loc, p) + HandoffMin), Matched: matched})
		}
	}
	sort.Slice(res, func(i, j int) bool {
		si, sj := res[i].Rating*2-res[i].DistanceKm, res[j].Rating*2-res[j].DistanceKm
		if si != sj {
			return si > sj
		}
		return res[i].ID < res[j].ID
	})
	if limit > 0 && len(res) > limit {
		res = res[:limit]
	}
	st.Returned = len(res)
	return res, st
}

func containsAll(have, want []string) bool {
	for _, w := range want {
		found := false
		for _, h := range have {
			if h == w {
				found = true
				break
			}
		}
		if !found {
			return false
		}
	}
	return true
}
