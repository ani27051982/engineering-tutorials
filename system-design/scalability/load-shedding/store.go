// The checkout's side effects: an in-memory inventory with reservations
// and orders keyed by idempotency key. A checkout is two writes (reserve the
// units, then create the order); shedding between them leaves units
// reserved for an order that does not exist. The service sheds only before
// the first write, and replays a finished order for a retried key.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"errors"
	"fmt"
	"sort"
	"sync"
)

// ErrOutOfStock is returned when a reservation does not fit.
var ErrOutOfStock = errors.New("out of stock")

// Order is a finished checkout.
type Order struct {
	ID    string `json:"order_id"`
	Key   string `json:"idempotency_key"`
	Item  string `json:"item"`
	Qty   int    `json:"qty"`
	Shard int    `json:"shard"`
}

// Store holds stock, reservations and orders. Safe for concurrent use.
type Store struct {
	mu       sync.Mutex
	stock    map[string]int // units on hand
	reserved map[string]int // units reserved by checkouts
	orders   map[string]Order
	seq      int
}

// NewStore starts with the given units on hand per item.
func NewStore(stock map[string]int) *Store {
	s := &Store{stock: map[string]int{}, reserved: map[string]int{}, orders: map[string]Order{}}
	for k, v := range stock {
		s.stock[k] = v
	}
	return s
}

// Reserve holds qty units of item (the first write of a checkout).
func (s *Store) Reserve(item string, qty int) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if qty <= 0 {
		return fmt.Errorf("bad qty %d", qty)
	}
	if s.reserved[item]+qty > s.stock[item] {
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

// CreateOrder records the order for key (the second write). A key that
// already has an order gets it back unchanged.
func (s *Store) CreateOrder(key, item string, qty, shard int) Order {
	s.mu.Lock()
	defer s.mu.Unlock()
	if o, ok := s.orders[key]; ok {
		return o
	}
	s.seq++
	o := Order{ID: fmt.Sprintf("ord-%05d", s.seq), Key: key, Item: item, Qty: qty, Shard: shard}
	s.orders[key] = o
	return o
}

// OrderFor returns the order already made for key, if any.
func (s *Store) OrderFor(key string) (Order, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	o, ok := s.orders[key]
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

// Orders returns every order sorted by id.
func (s *Store) Orders() []Order {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]Order, 0, len(s.orders))
	for _, o := range s.orders {
		out = append(out, o)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}
