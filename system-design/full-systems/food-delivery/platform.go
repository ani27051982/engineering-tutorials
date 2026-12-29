// The platform: cities as partitions, regions, city launch and regional
// failover, plus deterministic sample data.
//
// Partitioning is by city first: a city's orders, riders, coupons and stock
// live in one partition (one Engine here, one database shard group and one
// set of dispatch workers in production), because nearly every query and
// every transaction stays inside one city. Inside a city the rider index is
// split by cell. A new city is a new partition: launching one moves no data
// of the existing cities, which a hash(city) mod N layout cannot promise.
//
// Each partition has a home region and a standby region. In the design, orders
// and payments replicate synchronously to the standby (recovery point zero,
// because losing a paid order is not acceptable); rider positions are not
// replicated at all, since a fresh one arrives within seconds. The code here
// models the routing switch and what it does to positions and timers: before
// and after a failover it is the same Engine in the same process, nothing is
// copied, and nothing detects an outage by itself (SetRegion and Failover are
// called by the drill and the tests).
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"fmt"
	"log/slog"
	"math"
	"math/rand/v2"
	"sort"
	"strings"
	"sync"
)

// ErrRegionDown is returned for a city whose active region is down.
var ErrRegionDown = errors.New("the city's region is unavailable")

// CitySpec describes a city to launch.
type CitySpec struct {
	Name        string `json:"name"`
	Code        string `json:"code"`
	Center      Point  `json:"center"`
	Region      string `json:"region"`
	Standby     string `json:"standby_region"`
	Restaurants int    `json:"restaurants"`
	Riders      int    `json:"riders"`
	Seed        uint64 `json:"seed"`
}

// Partition is the routing entry of one city.
type Partition struct {
	City    string `json:"city"`
	Code    string `json:"code"`
	Home    string `json:"home_region"`
	Standby string `json:"standby_region"`
	Active  string `json:"active_region"`
}

// Platform routes requests to city partitions.
type Platform struct {
	mu       sync.RWMutex
	Cat      *Catalogue
	Gateway  *FakeGateway
	Cache    *MenuCache
	Clock    Clock
	Metrics  *Metrics
	Log      *slog.Logger
	cfg      EngineConfig
	engines  map[string]*Engine
	parts    map[string]*Partition
	regionUp map[string]bool
	Notifier *Notifier
	relay    *Relay
	tickMu   sync.Mutex
}

// PlatformConfig builds a platform.
type PlatformConfig struct {
	Engine  EngineConfig
	Cache   CacheConfig
	Clock   Clock
	Metrics *Metrics
	Logger  *slog.Logger
	Gateway *FakeGateway
}

// NewPlatform creates a platform with no cities.
func NewPlatform(c PlatformConfig) *Platform {
	gw := c.Gateway
	if gw == nil {
		gw = NewFakeGateway()
	}
	p := &Platform{Cat: NewCatalogue(8), Gateway: gw, Cache: NewMenuCache(c.Cache), Clock: clockOrReal(c.Clock),
		Metrics: c.Metrics, Log: c.Logger, cfg: c.Engine, engines: map[string]*Engine{}, parts: map[string]*Partition{},
		regionUp: map[string]bool{}, Notifier: NewNotifier()}
	p.relay = &Relay{Batch: 256, Consumers: []Consumer{p.Notifier, &CacheInvalidator{Cache: p.Cache, Inbox: NewInbox()}}}
	return p
}

// DefaultCities are the sample cities (coordinates of the city centres).
func DefaultCities() []CitySpec {
	return []CitySpec{
		{Name: "Bengaluru", Code: "blr", Center: Point{12.9716, 77.5946}, Region: "south", Standby: "west", Restaurants: 300, Riders: 400, Seed: 11},
		{Name: "Mumbai", Code: "bom", Center: Point{19.0760, 72.8777}, Region: "west", Standby: "south", Restaurants: 300, Riders: 400, Seed: 12},
		{Name: "Delhi", Code: "del", Center: Point{28.6139, 77.2090}, Region: "north", Standby: "west", Restaurants: 300, Riders: 400, Seed: 13},
	}
}

// LaunchCity adds a city as a new partition with seeded restaurants,
// riders and coupons. Existing partitions are not touched.
func (p *Platform) LaunchCity(s CitySpec) *Engine {
	cfg := p.cfg
	cfg.Seed = s.Seed
	e := NewEngine(s.Name, s.Code, cfg, EngineDeps{Catalogue: p.Cat, Gateway: p.Gateway, Clock: p.Clock, Metrics: p.Metrics,
		Logger: p.Log})
	SeedCity(p.Cat, e, s)
	p.mu.Lock()
	p.engines[s.Code] = e
	p.parts[s.Code] = &Partition{City: s.Name, Code: s.Code, Home: s.Region, Standby: s.Standby, Active: s.Region}
	for _, r := range []string{s.Region, s.Standby} {
		if _, ok := p.regionUp[r]; !ok {
			p.regionUp[r] = true
		}
	}
	p.mu.Unlock()
	return e
}

// Engine returns the partition of a city code, or ErrRegionDown.
func (p *Platform) Engine(code string) (*Engine, error) {
	p.mu.RLock()
	defer p.mu.RUnlock()
	e, ok := p.engines[code]
	if !ok {
		return nil, ErrNotFound
	}
	if !p.regionUp[p.parts[code].Active] {
		return nil, ErrRegionDown
	}
	return e, nil
}

// EngineFor routes any id (restaurant, order, rider) by its city prefix.
func (p *Platform) EngineFor(id string) (*Engine, error) {
	code, _, ok := strings.Cut(id, "-")
	if !ok {
		return nil, ErrNotFound
	}
	return p.Engine(code)
}

// EngineByName routes a city name (case-insensitive) or code.
func (p *Platform) EngineByName(city string) (*Engine, error) {
	p.mu.RLock()
	code := ""
	for c, e := range p.engines {
		if strings.EqualFold(e.City, city) || c == strings.ToLower(city) {
			code = c
		}
	}
	p.mu.RUnlock()
	if code == "" {
		return nil, ErrNotFound
	}
	return p.Engine(code)
}

// Codes returns every city code, sorted.
func (p *Platform) Codes() []string {
	p.mu.RLock()
	defer p.mu.RUnlock()
	return sortedKeys(p.engines)
}

// Partitions returns the routing table, sorted by code.
func (p *Platform) Partitions() []Partition {
	p.mu.RLock()
	defer p.mu.RUnlock()
	var out []Partition
	for _, c := range sortedKeys(p.parts) {
		out = append(out, *p.parts[c])
	}
	return out
}

// SetRegion marks a region up or down. When it comes back, the cities that
// are still active in it get their timers restarted before they serve again.
func (p *Platform) SetRegion(region string, up bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if up && !p.regionUp[region] {
		for c, pt := range p.parts {
			if pt.Active == region {
				p.engines[c].AfterOutage()
			}
		}
	}
	p.regionUp[region] = up
}

// Failover moves every partition active in a down region to its standby
// and returns the moved city codes. Rider positions start empty there, and
// the timers restart before the routing table sends the first request or tick.
func (p *Platform) Failover(region string) []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	var moved []string
	for _, c := range sortedKeys(p.parts) {
		pt := p.parts[c]
		if pt.Active == region && p.regionUp[pt.Standby] {
			p.engines[c].ResetRiderIndex()
			p.engines[c].AfterOutage()
			pt.Active = pt.Standby
			moved = append(moved, c)
		}
	}
	return moved
}

// Tick runs every reachable city's timers and publishes outbox events.
func (p *Platform) Tick() {
	p.tickMu.Lock()
	defer p.tickMu.Unlock()
	for _, c := range p.Codes() {
		e, err := p.Engine(c)
		if err != nil {
			continue
		}
		e.Tick()
		n := p.relay.Run(e.Outbox)
		if p.Metrics != nil && n > 0 {
			p.Metrics.OutboxSent.Add(float64(n), c)
		}
	}
}

// ---------------------------------------------------------------------------
// sample data
// ---------------------------------------------------------------------------

type cuisine struct {
	name   string
	suffix string
	dishes []string
	price  int // rupees, typical
}

var cuisines = []cuisine{
	{"biryani", "Biryani House", []string{"Chicken Biryani", "Mutton Biryani", "Veg Biryani", "Egg Biryani", "Raita"}, 280},
	{"north indian", "Dhaba", []string{"Paneer Butter Masala", "Dal Makhani", "Butter Naan", "Chicken Tikka", "Jeera Rice"}, 240},
	{"south indian", "Tiffins", []string{"Masala Dosa", "Idli Vada", "Rava Dosa", "Filter Coffee", "Pongal"}, 120},
	{"chinese", "Wok", []string{"Hakka Noodles", "Veg Manchurian", "Chilli Chicken", "Fried Rice", "Spring Rolls"}, 220},
	{"pizza", "Pizzeria", []string{"Margherita Pizza", "Farmhouse Pizza", "Pepperoni Pizza", "Garlic Bread", "Pasta Arrabbiata"}, 350},
	{"burgers", "Burgers", []string{"Chicken Burger", "Veg Burger", "Fries", "Milkshake", "Wrap"}, 200},
	{"desserts", "Sweets", []string{"Gulab Jamun", "Rasmalai", "Brownie", "Ice Cream", "Kulfi"}, 150},
	{"rolls", "Rolls", []string{"Chicken Kathi Roll", "Paneer Roll", "Egg Roll", "Mutton Roll", "Lassi"}, 160},
}

var prefixes = []string{"Saffron", "Tandoor", "Coastal", "Royal", "Urban", "Spice", "Green", "Golden", "Little", "Midnight", "Lake", "Old Town"}

// SeedCity fills the catalogue, the riders and the coupons of a city from
// its seed. The same spec always produces the same city.
func SeedCity(cat *Catalogue, e *Engine, s CitySpec) {
	rng := rand.New(rand.NewPCG(s.Seed, 7))
	place := func(coreKm, maxKm float64, coreShare float64) Point {
		r := maxKm * math.Sqrt(rng.Float64())
		if rng.Float64() < coreShare {
			r = coreKm * math.Sqrt(rng.Float64())
		}
		a := rng.Float64() * 2 * math.Pi
		return Offset(s.Center, r*math.Cos(a), r*math.Sin(a))
	}
	for i := 1; i <= s.Restaurants; i++ {
		cu := cuisines[rng.IntN(len(cuisines))]
		second := cuisines[rng.IntN(len(cuisines))]
		id := fmt.Sprintf("%s-r%04d", s.Code, i)
		r := Restaurant{ID: id, City: s.Name, Name: prefixes[rng.IntN(len(prefixes))] + " " + cu.suffix,
			Loc: place(2.5, 8, 0.45), RadiusKm: float64(4 + rng.IntN(4)), PrepMin: float64(10 + rng.IntN(16)),
			Rating: math.Round((3.5+rng.Float64()*1.4)*10) / 10, OpenMin: 11 * 60, CloseMin: 23*60 + 30}
		r.Cuisines = []string{cu.name}
		if second.name != cu.name && rng.Float64() < 0.4 {
			r.Cuisines = append(r.Cuisines, second.name)
		}
		switch x := rng.Float64(); {
		case x < 0.10:
			r.OpenMin, r.CloseMin = 18*60, 26*60 // 18:00 to 02:00
		case x < 0.15:
			r.OpenMin, r.CloseMin = 7*60, 16*60 // breakfast and lunch only
		}
		n := 0
		for ci, c := range r.Cuisines {
			for k, d := range c2(c, ci) {
				if k >= 4 {
					break
				}
				n++
				price := Money(int(float64(cuisineByName(c).price)*(0.7+0.6*rng.Float64()))/10*10) * 100
				r.Menu = append(r.Menu, MenuItem{ID: fmt.Sprintf("i%02d", n), Name: d, Price: price, Veg: isVeg(d)})
			}
		}
		if i%10 == 1 {
			n++
			r.Menu = append(r.Menu, MenuItem{ID: fmt.Sprintf("i%02d", n), Name: "Chef's Special Thali (limited)", Price: 34900, Stock: 25})
		}
		cat.Add(r)
		for _, it := range r.Menu {
			if it.Stock > 0 {
				e.SetupLimited(id, it.ID, it.Stock)
			}
		}
	}
	for i := 1; i <= s.Riders; i++ {
		e.RegisterRider(fmt.Sprintf("%s-d%04d", s.Code, i), place(3, 8, 0.5))
	}
	e.Coupons.Add(Coupon{Code: "WELCOME50", PercentOff: 50, MaxDiscount: 10000, MinOrder: 14900, TotalLimit: 1000, PerCustomer: 1})
	e.Coupons.Add(Coupon{Code: "DINNER20", PercentOff: 20, MaxDiscount: 6000, MinOrder: 24900, TotalLimit: 200})
}

func cuisineByName(n string) cuisine {
	for _, c := range cuisines {
		if c.name == n {
			return c
		}
	}
	return cuisines[0]
}

// c2 returns the dishes of a cuisine (the second cuisine of a restaurant
// contributes its later dishes so menus differ).
func c2(name string, idx int) []string {
	d := cuisineByName(name).dishes
	if idx == 0 {
		return d
	}
	out := append([]string(nil), d[2:]...)
	return out
}

func isVeg(d string) bool {
	l := strings.ToLower(d)
	for _, w := range []string{"chicken", "mutton", "egg", "pepperoni"} {
		if strings.Contains(l, w) {
			return false
		}
	}
	return true
}

// SortedRestaurants returns a city's restaurants sorted by id.
func (p *Platform) SortedRestaurants(code string) []Restaurant {
	var out []Restaurant
	for _, id := range p.Cat.IDs(cityName(p, code)) {
		r, _ := p.Cat.Get(id)
		out = append(out, r)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

func cityName(p *Platform, code string) string {
	p.mu.RLock()
	defer p.mu.RUnlock()
	if e, ok := p.engines[code]; ok {
		return e.City
	}
	return ""
}
