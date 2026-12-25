// Package ledger is the outside judge of the system. Clients write down
// every order that was acknowledged to them. At the end the ledger looks
// into the databases of all cells and says which orders are missing, which
// exist twice, and whether a customer ever had two owners. It shares no
// logic with the code that it judges.
//
// Author: Animesh Kumar Dubey
package ledger

import (
	"fmt"
	"sort"
	"sync"

	cells "tutorials/system-design/scalability/cell-based-architecture"
)

type who struct{ customer, cell string }

// Ledger is safe for concurrent use. Its clients use the idempotency key as
// the name of the item. An order is recognised by that name and not by its
// number, because a number can be given to another order after a loss.
type Ledger struct {
	mu    sync.Mutex
	acked map[string]map[string]string // customer, key, order id
	twice []string                     // one key, two different orders
	open  map[who]bool                 // who is served where at this moment
	two   []string                     // moments with two owners
	done  map[string]int               // customer and item: times the background job ran
}

// New creates an empty ledger.
func New() *Ledger {
	return &Ledger{acked: map[string]map[string]string{}, open: map[who]bool{}, done: map[string]int{}}
}

// Watch follows the commits of a cell's database. It notes every moment in
// which two cells serve the same customer, and every run of a background
// job.
func (l *Ledger) Watch(cell string, db *cells.DB) {
	db.Watch(func(r cells.Record) {
		l.mu.Lock()
		defer l.mu.Unlock()
		me := who{r.Customer, cell}
		// Rows that a move brings arrive while the customer is not open here.
		if r.Kind == cells.OrderRow && l.open[me] && r.Order.Confirmations > 0 {
			l.done[r.Customer+" "+r.Order.Item]++
		}
		if r.Kind != cells.OwnerRow {
			return
		}
		l.open[me] = r.Owner.State == cells.Active
		for w, open := range l.open {
			if l.open[me] && open && w.customer == r.Customer && w.cell != cell {
				l.two = append(l.two, fmt.Sprintf("%s is served by two cells", r.Customer))
			}
		}
	})
}

// Acked writes down that a client has the answer to an order.
func (l *Ledger) Acked(customer, key, id string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.acked[customer] == nil {
		l.acked[customer] = map[string]string{}
	}
	if old, ok := l.acked[customer][key]; ok && old != id {
		l.twice = append(l.twice, fmt.Sprintf("%s: key %s gave %s and then %s", customer, key, old, id))
	}
	l.acked[customer][key] = id
}

// Verdict is what the ledger found.
type Verdict struct {
	Acked       int      `json:"acknowledged"`
	Lost        int      `json:"lost"`            // acknowledged and not there
	Doubled     int      `json:"doubled"`         // one key, more than one order
	Unconfirmed int      `json:"never_confirmed"` // the background job got lost
	Reconfirmed int      `json:"confirmed_twice"` // the background job ran twice
	TwoOwners   int      `json:"two_owners"`      // moments with two cells serving
	Notes       []string `json:"notes,omitempty"` // the first few, in words
}

// OK reports whether nothing was found.
func (v Verdict) OK() bool {
	return v.Lost+v.Doubled+v.Unconfirmed+v.Reconfirmed+v.TwoOwners == 0
}

// Check compares the ledger with the databases. owner returns the database
// of the cell that the map names. Call it when every client has finished,
// every move is over and the workers have had time.
func (l *Ledger) Check(owner func(customer string) *cells.DB) Verdict {
	customers := l.customers()
	rows := map[string][]cells.Order{}
	for _, c := range customers { // without the lock: a commit may be waiting for it
		rows[c], _, _ = owner(c).Snapshot(c, 0, 1<<30) // not served there: no rows, and all are lost
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	v := Verdict{Doubled: len(l.twice), TwoOwners: len(l.two), Notes: append(append([]string{}, l.twice...), l.two...)}
	for _, c := range customers {
		found := map[string]int{}
		for _, o := range rows[c] {
			found[o.Item]++
			if o.Confirmations == 0 {
				v.Unconfirmed++
			}
		}
		for _, o := range rows[c] {
			if n := found[o.Item]; n > 1 {
				v.Doubled++
				v.Notes = append(v.Notes, fmt.Sprintf("%s: %d orders for key %s", c, n, o.Item))
				found[o.Item] = -1 // counted
			} else if n == 1 && l.done[c+" "+o.Item] > 1 {
				v.Reconfirmed++
			}
		}
		v.Acked += len(l.acked[c])
		for key := range l.acked[c] {
			if found[key] == 0 {
				v.Lost++
			}
		}
	}
	v.Notes = v.Notes[:min(len(v.Notes), 5)]
	return v
}

func (l *Ledger) customers() []string {
	l.mu.Lock()
	defer l.mu.Unlock()
	var out []string
	for c := range l.acked {
		out = append(out, c)
	}
	sort.Strings(out)
	return out
}
