// The database of one cell: orders, idempotency keys, the queue of
// background work and, next to them, who owns the customer. Everything
// changes through one commit log, so a snapshot plus the rest of the log is
// always the whole truth. That is what a move copies.
//
// The most important lines are in serve(): whether this cell owns the
// customer is checked in the same commit as the write. A check that runs
// before the commit leaves a gap in which the customer can be fenced and
// copied, and the write that follows is lost.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"fmt"
	"hash/fnv"
	"sort"
	"sync"
)

// Order is one row. Key is the client's idempotency key and Queued says
// that a background job for this order is waiting. Both belong to the
// customer's data like the rest, and both have to move with it.
type Order struct {
	Seq           int64  `json:"seq"`
	ID            string `json:"id"`
	Key           string `json:"key"`
	Item          string `json:"item"`
	Cents         int64  `json:"cents"`
	Queued        bool   `json:"queued"`
	Confirmations int    `json:"confirmations"`
}

// State is what a cell thinks of a customer.
type State string

// The states. A cell serves only customers that are Active.
const (
	None    State = ""        // never here, or a copy that was thrown away
	Staging State = "staging" // a copy that is being filled, not served
	Active  State = "active"  // owned and served
	Fenced  State = "fenced"  // about to leave: nothing is served, nothing changes
	Moved   State = "moved"   // gone; Owner.To says where
)

// Token numbers the commands of movers. Move counts the moves, Term who
// works on the move (it grows when another mover takes over) and Step the
// commands of that mover. A cell obeys a command only if its token is newer
// than every token it has seen for that customer. So a mover that wakes up
// too late, or a command that the network delivers twice, changes nothing.
type Token struct {
	Move uint64 `json:"move"`
	Term uint64 `json:"term"`
	Step uint64 `json:"step"`
}

func (t Token) after(u Token) bool {
	if t.Move != u.Move {
		return t.Move > u.Move
	}
	if t.Term != u.Term {
		return t.Term > u.Term
	}
	return t.Step > u.Step
}

// Owner is the cell's row about a customer. A copy that is being filled in a
// cell where the customer has been before keeps the old forwarding address:
// until the switch it is as true as it was.
type Owner struct {
	State   State  `json:"state"`
	Epoch   uint64 `json:"epoch"`             // of the map entry that this state belongs to
	To      string `json:"to,omitempty"`      // Moved, and Staging after it: the cell that has it now
	Applied uint64 `json:"applied,omitempty"` // Staging: how far the source's log has been copied
	Token   Token  `json:"token"`             // newest mover's command
}

// Digest sums up a customer's rows. Two copies with the same digest hold the
// same rows. It is kept up to date with every change, because it is compared
// while the customer waits.
type Digest struct {
	Orders int    `json:"orders"`
	Cents  int64  `json:"cents"`
	Queued int    `json:"queued"`
	Sum    uint64 `json:"sum"`
}

// Kind says what a record of the commit log changed.
type Kind string

// The kinds of records.
const (
	OrderRow Kind = "order" // Order as it is after the change
	OwnerRow Kind = "owner" // Owner as it is after the change
	Wipe     Kind = "wipe"  // all orders of the customer are gone
)

// Record is one entry of the commit log. It holds the row after the change
// and not the change, so applying it twice does no harm.
type Record struct {
	LSN      uint64 // position in the log, counting from 1
	Customer string
	Kind     Kind
	Order    Order
	Owner    Owner
}

// tenant is everything a cell stores about one customer.
type tenant struct {
	owner  Owner
	orders []Order // orders[i] has Seq i+1
	keys   map[string]int64
	queue  []int64
	digest Digest
}

func rowHash(o Order) uint64 {
	h := fnv.New64a()
	fmt.Fprintf(h, "%d %q %q %q %d %v %d", o.Seq, o.ID, o.Key, o.Item, o.Cents, o.Queued, o.Confirmations)
	return h.Sum64()
}

func (t *tenant) count(o Order, sign int) {
	t.digest.Orders += sign
	t.digest.Cents += int64(sign) * o.Cents
	t.digest.Sum += uint64(sign) * rowHash(o)
}

// apply carries out one record. Commits, imports and the recovery after a
// crash all end here.
func (t *tenant) apply(r Record) {
	switch r.Kind {
	case OwnerRow:
		t.owner = r.Owner
	case Wipe:
		*t = tenant{owner: t.owner, keys: map[string]int64{}}
	case OrderRow:
		o, waiting := r.Order, false
		if o.Seq > int64(len(t.orders)) {
			t.orders = append(t.orders, o)
		} else {
			old := t.orders[o.Seq-1]
			waiting = old.Queued
			t.count(old, -1)
			t.orders[o.Seq-1] = o
		}
		t.count(o, 1)
		if o.Key != "" {
			t.keys[o.Key] = o.Seq
		}
		if o.Queued && !waiting {
			t.queue = append(t.queue, o.Seq)
		}
		if waiting && !o.Queued {
			for i, seq := range t.queue {
				if seq == o.Seq {
					copy(t.queue[1:], t.queue[:i]) // i is almost always 0
					t.queue = t.queue[1:]
					break
				}
			}
		}
		t.digest.Queued = len(t.queue)
	}
}

// DB is the database of one cell. All servers of the cell share it. It is
// safe for concurrent use. A crash loses the tables in memory and keeps the
// log (see Recover); a real cell would run PostgreSQL or similar here.
type DB struct {
	mu      sync.Mutex
	log     []Record
	trimmed uint64             // LSN of the last record that is no longer in the log
	base    map[string]*tenant // the tables as of trimmed
	live    map[string]*tenant
	watch   func(Record)
}

// NewDB creates an empty database.
func NewDB() *DB { return &DB{base: map[string]*tenant{}, live: map[string]*tenant{}} }

// Watch calls f for every commit, inside the commit. Tests use it to check
// the rules of ownership at every single moment.
func (db *DB) Watch(f func(Record)) {
	db.mu.Lock()
	defer db.mu.Unlock()
	db.watch = f
}

func tenantIn(tables map[string]*tenant, customer string) *tenant {
	t := tables[customer]
	if t == nil {
		t = &tenant{keys: map[string]int64{}}
		tables[customer] = t
	}
	return t
}

func (db *DB) head() uint64 { return db.trimmed + uint64(len(db.log)) }

// commit appends a record and applies it. The caller holds the lock.
func (db *DB) commit(r Record) {
	r.LSN = db.head() + 1
	db.log = append(db.log, r)
	tenantIn(db.live, r.Customer).apply(r)
	if db.watch != nil {
		db.watch(r)
	}
}

// Recover throws the tables away and builds them again from the checkpoint
// and the log, as a restart after a crash does.
func (db *DB) Recover() {
	db.mu.Lock()
	defer db.mu.Unlock()
	db.live = map[string]*tenant{}
	for c, t := range db.base {
		db.live[c] = t.clone()
	}
	for _, r := range db.log {
		tenantIn(db.live, r.Customer).apply(r)
	}
}

func (t *tenant) clone() *tenant {
	c := *t
	c.orders = append([]Order(nil), t.orders...)
	c.queue = append([]int64(nil), t.queue...)
	c.keys = make(map[string]int64, len(t.keys))
	for k, v := range t.keys {
		c.keys[k] = v
	}
	return &c
}

// Trim moves everything but the newest keep records from the log into the
// checkpoint.
func (db *DB) Trim(keep int) {
	db.mu.Lock()
	defer db.mu.Unlock()
	n := len(db.log) - keep
	if n <= 0 {
		return
	}
	for _, r := range db.log[:n] {
		tenantIn(db.base, r.Customer).apply(r)
	}
	// Cut, not copied: this runs after every few orders with the lock held,
	// and the log is long. append moves it to a new place now and then.
	clear(db.log[:n])
	db.log = db.log[n:]
	db.trimmed += uint64(n)
}

// Call says for whom a request is, and at which epoch the router believes
// that this cell owns the customer.
type Call struct {
	Customer string
	Epoch    uint64
}

// movedError is ErrMoved together with where the customer is now.
type movedError struct {
	to    string
	epoch uint64
}

func (e *movedError) Error() string { return ErrMoved.Text }
func (e *movedError) Unwrap() error { return ErrMoved }

// serve returns the customer's tables if this cell owns them at the epoch of
// the call. The caller holds the lock and commits under it.
func (db *DB) serve(c Call) (*tenant, error) {
	t := tenantIn(db.live, c.Customer)
	switch o := t.owner; {
	case o.State == Active && o.Epoch == c.Epoch:
		return t, nil
	case o.State == Active && o.Epoch > c.Epoch:
		// The customer left and came back. The router is right about the cell
		// by accident; it gets the new epoch like any router with an old map.
		return nil, &movedError{"", o.Epoch}
	case (o.State == Moved || o.State == Staging) && o.Epoch > c.Epoch:
		return nil, &movedError{o.To, o.Epoch}
	default:
		// Fenced, or the map is ahead of this cell: it has yet to be opened.
		// Reads wait as well. This cell cannot know whether the new one is
		// already taking writes, so an answer from here could be out of date.
		return nil, ErrPaused
	}
}

// Create stores an order and queues its confirmation, in one commit. With a
// key that was used before it returns the order of that time, and false.
func (db *DB) Create(c Call, key, item string, cents int64) (Order, bool, error) {
	db.mu.Lock()
	defer db.mu.Unlock()
	t, err := db.serve(c)
	if err != nil {
		return Order{}, false, err
	}
	if seq, ok := t.keys[key]; ok {
		o := t.orders[seq-1]
		if o.Item != item || o.Cents != cents {
			return Order{}, false, ErrKeyReused
		}
		return o, false, nil
	}
	seq := int64(len(t.orders) + 1)
	o := Order{Seq: seq, ID: fmt.Sprintf("%s-%d", c.Customer, seq), Key: key, Item: item, Cents: cents, Queued: true}
	db.commit(Record{Customer: c.Customer, Kind: OrderRow, Order: o})
	return o, true, nil
}

// List returns up to limit orders that follow the one numbered after.
func (db *DB) List(c Call, after int64, limit int) ([]Order, error) {
	db.mu.Lock()
	defer db.mu.Unlock()
	t, err := db.serve(c)
	if err != nil {
		return nil, err
	}
	return page(t.orders, after, limit), nil
}

func page(orders []Order, after int64, limit int) []Order {
	from := min(max(after, 0), int64(len(orders)))
	return append([]Order{}, orders[from:min(from+int64(limit), int64(len(orders)))]...)
}

// Total returns the sums over a customer's orders.
func (db *DB) Total(c Call) (Digest, error) {
	db.mu.Lock()
	defer db.mu.Unlock()
	t, err := db.serve(c)
	if err != nil {
		return Digest{}, err
	}
	return t.digest, nil
}

// Confirm is the background worker's work: it confirms up to each waiting
// orders of every customer that the cell owns. The job, its result and the
// check of ownership are one commit, so a job that has moved away is not
// done here as well.
func (db *DB) Confirm(each int) (done int) {
	db.mu.Lock()
	defer db.mu.Unlock()
	var busy []string
	for c, t := range db.live {
		if t.owner.State == Active && len(t.queue) > 0 {
			busy = append(busy, c)
		}
	}
	sort.Strings(busy)
	for _, c := range busy {
		t := db.live[c]
		for i := 0; i < each && len(t.queue) > 0; i++ {
			o := t.orders[t.queue[0]-1]
			o.Queued = false
			o.Confirmations++
			db.commit(Record{Customer: c, Kind: OrderRow, Order: o})
			done++
		}
	}
	return done
}

// What follows is for the control plane.

// Status returns the row about a customer and the digest of its orders.
func (db *DB) Status(customer string) (Owner, Digest) {
	db.mu.Lock()
	defer db.mu.Unlock()
	t := tenantIn(db.live, customer)
	return t.owner, t.digest
}

// Sizes returns how many customers are in each state, and the head of the
// log.
func (db *DB) Sizes() (map[State]int, uint64) {
	db.mu.Lock()
	defer db.mu.Unlock()
	n := map[State]int{}
	for _, t := range db.live {
		if t.owner.State != None {
			n[t.owner.State]++
		}
	}
	return n, db.head()
}

// OpenNew starts serving a customer that has just been placed here. Epoch 1
// is a customer's first; every later one comes from a move.
func (db *DB) OpenNew(customer string) error {
	db.mu.Lock()
	defer db.mu.Unlock()
	switch o := tenantIn(db.live, customer).owner; {
	case o == Owner{}:
		db.commit(Record{Customer: customer, Kind: OwnerRow, Owner: Owner{State: Active, Epoch: 1}})
		return nil
	case o.Epoch == 1 && o.State != Staging:
		return nil // opened before
	default:
		return ErrState
	}
}

// command runs one step of a move: it refuses an old token, lets change
// work on the owner row, and commits the result.
func (db *DB) command(customer string, tok Token, change func(t *tenant, o *Owner) error) error {
	db.mu.Lock()
	defer db.mu.Unlock()
	t := tenantIn(db.live, customer)
	if !tok.after(t.owner.Token) {
		return ErrStaleMover
	}
	o := t.owner
	if err := change(t, &o); err != nil {
		return err
	}
	o.Token = tok
	db.commit(Record{Customer: customer, Kind: OwnerRow, Owner: o})
	return nil
}

// Stage makes room for a copy that starts at position from of the source's
// log. What an earlier attempt left here is thrown away. A customer that this
// cell owns is never overwritten.
func (db *DB) Stage(tok Token, customer string, from uint64) error {
	return db.command(customer, tok, func(_ *tenant, o *Owner) error {
		if o.State == Active || o.State == Fenced {
			return ErrState
		}
		db.commit(Record{Customer: customer, Kind: Wipe})
		*o = Owner{State: Staging, Epoch: o.Epoch, To: o.To, Applied: from}
		return nil
	})
}

// Import stores rows of the snapshot (from equals to) or of the log between
// two positions. Rows must follow the ones before without a gap. Sending the
// same rows again, because the answer was lost, is fine: they are the rows
// after the change.
func (db *DB) Import(tok Token, customer string, from, to uint64, rows []Order) error {
	return db.command(customer, tok, func(t *tenant, o *Owner) error {
		if o.State != Staging || (o.Applied != from && o.Applied != to) {
			return ErrState
		}
		have := int64(len(t.orders))
		for _, r := range rows {
			if r.Seq < 1 || r.Seq > have+1 {
				return fmt.Errorf("%w: order %d does not follow order %d", ErrState, r.Seq, have)
			}
			have = max(have, r.Seq)
		}
		for _, r := range rows {
			db.commit(Record{Customer: customer, Kind: OrderRow, Order: r})
		}
		o.Applied = to
		return nil
	})
}

// Fence stops serving the customer and returns the end of the log. Every
// write that was accepted before has a position up to it, and there will be
// none after it.
func (db *DB) Fence(tok Token, customer string, epoch uint64) (end uint64, err error) {
	err = db.command(customer, tok, func(_ *tenant, o *Owner) error {
		if (o.State != Active && o.State != Fenced) || o.Epoch != epoch {
			return ErrState
		}
		o.State = Fenced
		end = db.head()
		return nil
	})
	return end, err
}

// Unfence serves the customer again, after a move that was called off. It is
// also right for a customer that was never fenced: the new token then keeps
// a late Fence of the old mover out.
func (db *DB) Unfence(tok Token, customer string, epoch uint64) error {
	return db.command(customer, tok, func(_ *tenant, o *Owner) error {
		if (o.State != Active && o.State != Fenced) || o.Epoch != epoch {
			return ErrState
		}
		o.State = Active
		return nil
	})
}

// Activate opens a finished copy at the new epoch. The copy must reach to
// the end of the source's log.
func (db *DB) Activate(tok Token, customer string, epoch, end uint64) error {
	return db.command(customer, tok, func(_ *tenant, o *Owner) error {
		if o.State == Active && o.Epoch == epoch {
			return nil // the answer to the first call was lost
		}
		if o.State != Staging || o.Applied != end {
			return ErrState
		}
		*o = Owner{State: Active, Epoch: epoch}
		return nil
	})
}

// Leave turns a fenced customer into a forwarding address.
func (db *DB) Leave(tok Token, customer string, epoch uint64, to string) error {
	return db.command(customer, tok, func(_ *tenant, o *Owner) error {
		if o.State != Fenced && o.State != Moved {
			return ErrState
		}
		*o = Owner{State: Moved, Epoch: epoch, To: to}
		return nil
	})
}

// Drop deletes the rows of a customer that has left, or of a copy that is
// not needed. The forwarding address and the token stay for good: they are
// what keeps old routers and old movers out.
func (db *DB) Drop(tok Token, customer string) error {
	return db.command(customer, tok, func(_ *tenant, o *Owner) error {
		if o.State == Active || o.State == Fenced {
			return ErrState
		}
		db.commit(Record{Customer: customer, Kind: Wipe})
		if o.State == Staging {
			back := Owner{Epoch: o.Epoch, To: o.To}
			if o.To != "" {
				back.State = Moved // it was a forwarding address before, and is one again
			}
			*o = back
		}
		return nil
	})
}

// Snapshot returns up to limit rows that follow row after, and the end of
// the log before they were read. A mover reads page after page while writes
// go on, and then repeats the log from the position of the first page.
func (db *DB) Snapshot(customer string, after int64, limit int) (rows []Order, end uint64, err error) {
	db.mu.Lock()
	defer db.mu.Unlock()
	t := tenantIn(db.live, customer)
	if t.owner.State != Active && t.owner.State != Fenced {
		return nil, 0, ErrState
	}
	return page(t.orders, after, limit), db.head(), nil
}

// Changes returns up to limit rows of a customer that were committed after
// position from, the position up to which that is everything, and how many
// more there are.
func (db *DB) Changes(customer string, from uint64, limit int) (rows []Order, to uint64, more int, err error) {
	db.mu.Lock()
	defer db.mu.Unlock()
	if from < db.trimmed {
		return nil, 0, 0, ErrLogGone
	}
	to = db.head()
	for _, r := range db.log[min(from-db.trimmed, uint64(len(db.log))):] {
		if r.Customer != customer || r.Kind != OrderRow {
			continue
		}
		if len(rows) == limit {
			if more == 0 {
				to = r.LSN - 1
			}
			more++
			continue
		}
		rows = append(rows, r.Order)
	}
	return rows, to, more, nil
}
