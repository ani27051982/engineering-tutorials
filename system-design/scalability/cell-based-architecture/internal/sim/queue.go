// Queues in virtual time. A pool is the servers of one cell: every request
// takes the slot that is free first and waits for it if none is. No formula
// is involved; the waiting comes out of the arrivals.
//
// Author: Animesh Kumar Dubey

package sim

import (
	"math"
	"math/rand/v2"
	"sort"
)

// job is a request that has a slot.
type job struct {
	start, end float64
	customer   int
	took       float64
}

// pool is a group of servers with slots. Times are in seconds.
type pool struct {
	free      []float64 // per slot: when its last job ends
	jobs      [][]job   // per slot: what has not ended yet
	perServer int
	crashes   int
}

func newPool(servers, perServer int) *pool {
	return &pool{free: make([]float64, servers*perServer), jobs: make([][]job, servers*perServer), perServer: perServer}
}

// arrive gives a request the slot that is free first. ok is false if it
// would have to wait longer than patience; then it takes no slot.
func (p *pool) arrive(t, service, patience float64, customer int) (took float64, ok bool) {
	best := 0
	for i, f := range p.free {
		if f < p.free[best] {
			best = i
		}
	}
	start := max(t, p.free[best])
	if start-t > patience {
		return patience, false
	}
	list := p.jobs[best]
	for len(list) > 0 && list[0].end <= t {
		list = list[1:]
	}
	end := start + service
	p.free[best], p.jobs[best] = end, append(list, job{start, end, customer, end - t})
	return end - t, true
}

// crash stops the server that would take the next request, until time back.
// It returns the jobs that break. hit is false if no server was up.
func (p *pool) crash(t, back float64) (broken []job, hit bool) {
	best := 0
	for i, f := range p.free {
		if f < p.free[best] {
			best = i
		}
	}
	server := best / p.perServer
	if p.free[best] > t+2 {
		return nil, false // the request would not get a server in time
	}
	p.crashes++
	for i := server * p.perServer; i < (server+1)*p.perServer; i++ {
		for _, j := range p.jobs[i] {
			if j.end > t {
				broken = append(broken, j)
			}
		}
		p.jobs[i] = nil
		p.free[i] = back
	}
	return broken, true
}

// histogram counts times in steps of 2%, so that millions of them fit into a
// few hundred numbers.
type histogram struct {
	n     int
	count [1200]int
}

const histogramFloor = 1e-5 // seconds

func bucketOf(seconds float64) int {
	return min(max(int(math.Log(seconds/histogramFloor)/math.Log(1.02)), 0), 1199)
}

func (h *histogram) add(seconds float64, n int) {
	h.n += n
	h.count[bucketOf(seconds)] += n
}

// percentile returns milliseconds, rounded to three digits.
func (h *histogram) percentile(p float64) float64 {
	rank, seen := int(math.Ceil(p/100*float64(h.n))), 0
	for i, c := range h.count {
		if seen += c; seen >= rank && seen > 0 {
			return digits(1000*histogramFloor*math.Pow(1.02, float64(i)+0.5), 3)
		}
	}
	return 0
}

// digits rounds to n significant digits.
func digits(x float64, n int) float64 {
	if x == 0 {
		return 0
	}
	scale := math.Pow(10, float64(n)-math.Ceil(math.Log10(math.Abs(x))))
	return math.Round(x*scale) / scale
}

// Round rounds to n digits after the point.
func Round(x float64, n int) float64 {
	scale := math.Pow(10, float64(n))
	return math.Round(x*scale) / scale
}

// crowd is a set of customers of uneven size: the k-th has a share of about
// 1/k^0.8 of the traffic.
type crowd struct {
	share []float64
	alias []int // Walker's alias method: a random customer in constant time
	keep  []float64
}

func newCrowd(n int) *crowd {
	c := &crowd{share: make([]float64, n), alias: make([]int, n), keep: make([]float64, n)}
	sum := 0.0
	for i := range c.share {
		c.share[i] = math.Pow(float64(i+1), -0.8)
		sum += c.share[i]
	}
	var small, large []int
	for i := range c.share {
		c.share[i] /= sum
		c.keep[i], c.alias[i] = c.share[i]*float64(n), i
		if c.keep[i] < 1 {
			small = append(small, i)
		} else {
			large = append(large, i)
		}
	}
	for len(small) > 0 && len(large) > 0 {
		s, l := small[len(small)-1], large[len(large)-1]
		small = small[:len(small)-1]
		c.alias[s] = l
		if c.keep[l] -= 1 - c.keep[s]; c.keep[l] < 1 {
			large = large[:len(large)-1]
			small = append(small, l)
		}
	}
	return c
}

func (c *crowd) pick(r *rand.Rand) int {
	if i := r.IntN(len(c.share)); r.Float64() < c.keep[i] {
		return i
	} else {
		return c.alias[i]
	}
}

// assign places the customers like the map store does, the largest first:
// each into the cell with the most room.
func (c *crowd) assign(cells int) (cellOf []int, load []float64) {
	cellOf, load = make([]int, len(c.share)), make([]float64, cells)
	for i, s := range c.share {
		best := 0
		for k := range load {
			if load[k] < load[best] {
				best = k
			}
		}
		cellOf[i] = best
		load[best] += s
	}
	return cellOf, load
}

// Blast is what one incident did.
type Blast struct {
	Cells     int     `json:"cells"`
	Servers   int     `json:"servers_per_cell"`
	Hit       int     `json:"customers_hit"` // with at least one failed request, the culprit not counted
	HitPct    float64 `json:"customers_hit_pct"`
	Failed    int     `json:"failed_requests"` // of the others
	Requests  int     `json:"requests"`
	Crashes   int     `json:"server_crashes"`
	CellsHit  int     `json:"cells_hit"`
	WorstP99  float64 `json:"p99_ms_in_the_cell"`
	OthersP99 float64 `json:"p99_ms_elsewhere"` // 0: there is no elsewhere
}

// BlastConfig describes the traffic and the incident.
type BlastConfig struct {
	Customers  int
	Rate       float64 // requests per second, all customers
	Servers    int     // in total, one slot each
	Service    float64 // mean seconds per request
	Seconds    float64
	From, To   float64 // the incident
	Crash      float64 // crashing requests per second, the retries included
	Restart    float64 // seconds until a crashed server is back
	Flood      float64 // extra requests per second of the culprit
	FloodLimit float64 // what the routers let through of them (0: all)
	Seed       uint64
}

// DefaultBlast is the traffic of the example: 40 servers at half load.
func DefaultBlast() BlastConfig {
	return BlastConfig{Customers: 1000, Rate: 400, Servers: 40, Service: 0.05, Seconds: 300, From: 60, To: 180, Restart: 20, Seed: 3}
}

// culprit is the customer who sends the bad requests: one of ordinary size.
const culprit = 100

// RunBlast plays the incident against a number of cells that share the same
// number of servers.
func RunBlast(cfg BlastConfig, cells int) Blast {
	r := rand.New(rand.NewPCG(cfg.Seed, 1)) // the same arrivals for every number of cells
	people := newCrowd(cfg.Customers)
	cellOf, _ := people.assign(cells)
	pools := make([]*pool, cells)
	for i := range pools {
		pools[i] = newPool(cfg.Servers/cells, 1)
	}
	const patience = 2.0
	res := Blast{Cells: cells, Servers: cfg.Servers / cells}
	hit, cellHit := map[int]bool{}, map[int]bool{}
	var inside, outside histogram
	fail := func(customer int) {
		if customer != culprit {
			res.Failed++
			hit[customer] = true
			cellHit[cellOf[customer]] = true
		}
	}
	type event struct {
		t    float64
		what int // 0: request, 1: crash, 2: flood
	}
	var events []event
	add := func(what int, rate, from, to float64) {
		if rate <= 0 {
			return
		}
		for t := from + r.ExpFloat64()/rate; t < to; t += r.ExpFloat64() / rate {
			events = append(events, event{t, what})
		}
	}
	flood := cfg.Flood
	if cfg.FloodLimit > 0 {
		flood = min(flood, cfg.FloodLimit)
	}
	add(0, cfg.Rate, 0, cfg.Seconds)
	add(1, cfg.Crash, cfg.From, cfg.To)
	add(2, flood, cfg.From, cfg.To)
	sort.SliceStable(events, func(i, j int) bool { return events[i].t < events[j].t })
	bad := cellOf[culprit]
	for _, e := range events {
		customer, service := culprit, cfg.Service*r.ExpFloat64()
		switch e.what {
		case 1:
			broken, _ := pools[bad].crash(e.t, e.t+cfg.Restart)
			for _, j := range broken {
				fail(j.customer)
			}
			continue
		case 0:
			customer = people.pick(r)
			res.Requests++
		}
		took, ok := pools[cellOf[customer]].arrive(e.t, service, patience, customer)
		if customer != culprit && e.t >= cfg.From && e.t < cfg.To {
			if cellOf[customer] == bad {
				inside.add(took, 1)
			} else {
				outside.add(took, 1)
			}
		}
		if !ok {
			fail(customer)
		}
	}
	for _, p := range pools {
		res.Crashes += p.crashes
	}
	res.Hit, res.CellsHit = len(hit), len(cellHit)
	res.HitPct = Round(100*float64(res.Hit)/float64(cfg.Customers), 1)
	res.WorstP99, res.OthersP99 = inside.percentile(99), outside.percentile(99)
	return res
}
