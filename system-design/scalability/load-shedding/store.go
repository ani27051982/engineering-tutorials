// The checkout's side effects: an in-memory inventory with reservations
// and orders keyed by tenant and idempotency key. A checkout is two writes
// (reserve the units, then create the order); shedding between them leaves
// units reserved for an order that does not exist. The service sheds only
// before the first write, and replays a finished order for a retried key.
// A key is claimed before admission, so a retry that arrives while the
// first attempt is still queued or running waits for it instead of
// reserving a second time.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"context"
	"errors"
	"fmt"
	"sort"
	"sync"
)

// ErrOutOfStock is returned when a reservation does not fit.
var ErrOutOfStock = errors.New("out of stock")

// ErrKeyReused is returned by Claim when the idempotency key belongs to a
// checkout of something else.
var ErrKeyReused = errors.New("Idempotency-Key was already used for another item or quantity")

// ErrKeyBusy is returned by Claim when too many requests already wait for
// the checkout that holds the key.
var ErrKeyBusy = errors.New("too many requests with this Idempotency-Key")

// maxKeyWaiters bounds the requests that wait for one running checkout: a
// client that retries has one, so more is a retry storm on one key.
const maxKeyWaiters = 4

// Order is a finished checkout.
type Order struct {
	ID    string `json:"order_id"`
	Key   string `json:"idempotency_key"`
	Item  string `json:"item"`
	Qty   int    `json:"qty"`
	Shard int    `json:"shard"`
}

// orderKey names one checkout. The tenant is part of it, so two callers that
// pick the same idempotency key never see each other's order.
type orderKey struct{ tenant, key string }

// claim is a checkout that is queued or running. done is closed when it ends.
type claim struct {
	item    string
	qty     int
	waiting int
	done    chan struct{}
}

// Store holds stock, reservations and orders. Safe for concurrent use.
type Store struct {
	mu       sync.Mutex
	stock    map[string]int // units on hand
	reserved map[string]int // units reserved by checkouts
	orders   map[orderKey]Order
	claims   map[orderKey]*claim
	seq      int
}

// NewStore starts with the given units on hand per item.
func NewStore(stock map[string]int) *Store {
	s := &Store{stock: map[string]int{}, reserved: map[string]int{}, orders: map[orderKey]Order{},
		claims: map[orderKey]*claim{}}
	for k, v := range stock {
		s.stock[k] = v
	}
	return s
}

// Claim takes the key for one checkout of qty units of item. It returns the
// finished order and true if there is one. If another request with the key
// is queued or running, it waits until that one ends (or ctx does) and looks
// again: the order is then a replay, or the first attempt was shed and the
// key is free. With neither, the caller owns the key and must call EndClaim.
func (s *Store) Claim(ctx context.Context, tenant, key, item string, qty int) (Order, bool, error) {
	k := orderKey{tenant, key}
	s.mu.Lock()
	defer s.mu.Unlock()
	for {
		if o, ok := s.orders[k]; ok {
			if o.Item != item || o.Qty != qty {
				return Order{}, false, ErrKeyReused
			}
			return o, true, nil
		}
		c, running := s.claims[k]
		switch {
		case !running:
			s.claims[k] = &claim{item: item, qty: qty, done: make(chan struct{})}
			return Order{}, false, nil
		case c.item != item || c.qty != qty:
			return Order{}, false, ErrKeyReused
		case c.waiting >= maxKeyWaiters:
			return Order{}, false, ErrKeyBusy
		}
		c.waiting++
		s.mu.Unlock()
		select {
		case <-c.done:
		case <-ctx.Done():
		}
		s.mu.Lock()
		c.waiting--
		if ctx.Err() != nil {
			return Order{}, false, ctx.Err()
		}
	}
}

// EndClaim gives the key back and wakes the requests that wait for it. Call
// it when the checkout has its order, and also when it was shed or failed.
func (s *Store) EndClaim(tenant, key string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := orderKey{tenant, key}
	if c, ok := s.claims[k]; ok {
		delete(s.claims, k)
		close(c.done)
	}
}

// Reserve holds qty units of item (the first write of a checkout).
func (s *Store) Reserve(item string, qty int) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if qty <= 0 {
		return fmt.Errorf("bad qty %d", qty)
	}
	// Compared this way round, a huge qty cannot overflow the sum.
	if qty > s.stock[item]-s.reserved[item] {
		return ErrOutOfStock
	}
	s.reserved[item] += qty
	return nil
}

// Unreserve gives units back (the compensation for a failed checkout).
func (s *Store) Unreserve(item string, qty int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.reserved[item] = max(0, s.reserved[item]-qty)
}

// CreateOrder records the order for the tenant's key (the second write). A
// key that already has an order gets it back unchanged.
func (s *Store) CreateOrder(tenant, key, item string, qty, shard int) Order {
	s.mu.Lock()
	defer s.mu.Unlock()
	k := orderKey{tenant, key}
	if o, ok := s.orders[k]; ok {
		return o
	}
	s.seq++
	o := Order{ID: fmt.Sprintf("ord-%05d", s.seq), Key: key, Item: item, Qty: qty, Shard: shard}
	s.orders[k] = o
	return o
}

// OrderFor returns the order already made for the tenant's key, if any.
func (s *Store) OrderFor(tenant, key string) (Order, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	o, ok := s.orders[orderKey{tenant, key}]
	return o, ok
}

// Totals returns reserved units, ordered units and the number of orders.
// reserved > ordered means a checkout was stopped between its two writes.
func (s *Store) Totals() (reserved, ordered, orders int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	for _, v := range s.reserved {
		reserved += v
	}
	for _, o := range s.orders {
		ordered += o.Qty
	}
	return reserved, ordered, len(s.orders)
}

// Orders returns every order, oldest first.
func (s *Store) Orders() []Order {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]Order, 0, len(s.orders))
	for _, o := range s.orders {
		out = append(out, o)
	}
	// Ids are zero-padded to five digits only, so ord-100000 is longer than
	// ord-99999 and must come after it.
	sort.Slice(out, func(i, j int) bool {
		if a, b := out[i].ID, out[j].ID; len(a) != len(b) {
			return len(a) < len(b)
		}
		return out[i].ID < out[j].ID
	})
	return out
}
