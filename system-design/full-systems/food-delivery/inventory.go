// Inventory of limited items (a daily special with 20 portions). Selling
// the last portion twice is the classic check-then-act race: two orders
// read "1 left", both decide there is enough, both write. Inventory does the
// check and the decrement in one step under one lock, the in-memory
// equivalent of
//
//	UPDATE stock SET left = left - :qty WHERE item = :id AND left >= :qty
//
// and checks the affected row count. Reservations are kept per order so the
// saga's compensation (restaurant rejects, payment fails) releases exactly
// what that order took, once.
//
// NaiveInventory is the buggy version, kept so a test and a worked example
// can show the oversell with a fixed interleaving.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"sort"
	"sync"
)

// ErrSoldOut is returned when a limited item has fewer portions than asked.
var ErrSoldOut = errors.New("sold out")

// Line is one item and quantity in a cart or order.
type Line struct {
	ItemID string `json:"item_id"`
	Qty    int    `json:"qty"`
}

// Inventory tracks portions left of limited items, keyed by
// restaurant/item.
type Inventory struct {
	mu       sync.Mutex
	left     map[string]int
	initial  map[string]int
	reserved map[string][]Line // order id -> lines it reserved (with restaurant prefix)
	onSold   func(key string)  // called (under no lock) when an item reaches 0
	onBack   func(key string)  // called (under no lock) when a sold-out item has portions again
}

// NewInventory creates an empty inventory.
func NewInventory() *Inventory {
	return &Inventory{left: map[string]int{}, initial: map[string]int{}, reserved: map[string][]Line{}}
}

func invKey(restaurantID, itemID string) string { return restaurantID + "/" + itemID }

// Set registers a limited item with n portions.
func (inv *Inventory) Set(restaurantID, itemID string, n int) {
	inv.mu.Lock()
	defer inv.mu.Unlock()
	k := invKey(restaurantID, itemID)
	inv.left[k] = n
	inv.initial[k] = n
}

// Left returns portions left and whether the item is limited at all.
func (inv *Inventory) Left(restaurantID, itemID string) (int, bool) {
	inv.mu.Lock()
	defer inv.mu.Unlock()
	n, ok := inv.left[invKey(restaurantID, itemID)]
	return n, ok
}

// Reserve takes the portions for every limited line of an order, all or
// nothing. It is idempotent per order id: a second call for the same order
// returns nil without taking more.
func (inv *Inventory) Reserve(orderID, restaurantID string, lines []Line) error {
	inv.mu.Lock()
	if _, done := inv.reserved[orderID]; done {
		inv.mu.Unlock()
		return nil
	}
	need := map[string]int{}
	for _, l := range lines {
		k := invKey(restaurantID, l.ItemID)
		if _, limited := inv.left[k]; limited {
			need[k] += l.Qty
		}
	}
	for k, q := range need {
		if inv.left[k] < q {
			inv.mu.Unlock()
			return ErrSoldOut
		}
	}
	var took []Line
	var soldOut []string
	for _, k := range sortedKeys(need) {
		inv.left[k] -= need[k]
		took = append(took, Line{ItemID: k, Qty: need[k]})
		if inv.left[k] == 0 {
			soldOut = append(soldOut, k)
		}
	}
	inv.reserved[orderID] = took
	cb := inv.onSold
	inv.mu.Unlock()
	if cb != nil {
		for _, k := range soldOut {
			cb(k)
		}
	}
	return nil
}

// Release gives back what an order reserved (compensation). Idempotent.
func (inv *Inventory) Release(orderID string) {
	inv.mu.Lock()
	var back []string
	for _, l := range inv.reserved[orderID] {
		if inv.left[l.ItemID] == 0 && l.Qty > 0 {
			back = append(back, l.ItemID)
		}
		inv.left[l.ItemID] += l.Qty
	}
	if _, ok := inv.reserved[orderID]; ok {
		inv.reserved[orderID] = nil // keep the key: a late Reserve retry must not take again
	}
	cb := inv.onBack
	inv.mu.Unlock()
	if cb != nil {
		for _, k := range back {
			cb(k)
		}
	}
}

// Totals returns, over every limited item, portions at start, left now,
// and held by orders (sold or reserved). initial == left + held always.
func (inv *Inventory) Totals() (initial, left, held int) {
	inv.mu.Lock()
	defer inv.mu.Unlock()
	for k, n := range inv.initial {
		initial += n
		left += inv.left[k]
	}
	for _, ls := range inv.reserved {
		for _, l := range ls {
			held += l.Qty
		}
	}
	return
}

func sortedKeys[V any](m map[string]V) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

// NaiveInventory is the buggy check-then-act version: Check reads, Commit
// writes what the caller computed from that read. Two requests that both
// Check before either Commits both see the last portion.
type NaiveInventory struct {
	mu   sync.Mutex
	left map[string]int
	Sold map[string]int
}

// NewNaiveInventory creates the buggy store.
func NewNaiveInventory() *NaiveInventory {
	return &NaiveInventory{left: map[string]int{}, Sold: map[string]int{}}
}

// Set registers a limited item.
func (n *NaiveInventory) Set(key string, left int) {
	n.mu.Lock()
	n.left[key] = left
	n.mu.Unlock()
}

// Check reads portions left (step 1 of the race).
func (n *NaiveInventory) Check(key string) int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.left[key]
}

// Commit writes seen-qty back and counts the sale (step 2 of the race).
func (n *NaiveInventory) Commit(key string, seen, qty int) {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.left[key] = seen - qty
	n.Sold[key] += qty
}
