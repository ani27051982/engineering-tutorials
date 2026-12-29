// The map store: the small database of the control plane. It holds the map
// of customers to cells, the size of every customer and cell, and the
// journal of the moves. Map and journal lie in one database on purpose. The
// change of the map and "this move can no longer be called off" are then one
// commit, and so are "called off" and "the map will not change any more".
// Whichever comes first decides, whatever the network delivers late.
//
// No customer's request ever waits for this store.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"context"
	"fmt"
	"net/http"
	"sort"
	"sync"
	"time"
)

// MoveState is how far a move has come, as written in the journal before the
// next step starts.
type MoveState string

// The states of a move, in order.
const (
	Copying   MoveState = "copying"   // 1. the target gets a snapshot
	Following MoveState = "following" // 2. the target follows the source's log
	Switching MoveState = "switching" // 3. the source is fenced, the rest is copied
	Switched  MoveState = "switched"  //    the map has changed: no way back
	Cleaning  MoveState = "cleaning"  // 4. the source forwards; its rows go later
	Done      MoveState = "done"
	Aborting  MoveState = "aborting" // called off: open the source, drop the copy
	Aborted   MoveState = "aborted"
)

// next lists the steps that Advance allows. Switched and Aborting are not
// among them: only Switch and Abort lead there.
var next = map[MoveState][]MoveState{
	Copying:   {Following},
	Following: {Switching, Copying}, // back, if the log has been trimmed
	Switched:  {Cleaning},
	Cleaning:  {Done},
	Aborting:  {Aborted},
}

// beforeSwitch reports whether the map still names the source.
func (s MoveState) beforeSwitch() bool { return s == Copying || s == Following || s == Switching }

// waiting reports whether the customer may be served by nobody just now, so
// that a move in this state is urgent.
func (s MoveState) waiting() bool { return s == Switching || s == Switched || s == Aborting }

// Move is one entry of the journal.
type Move struct {
	ID       uint64    `json:"id"`
	Term     uint64    `json:"term"` // grows when another mover takes over
	Customer string    `json:"customer"`
	From     string    `json:"from"`
	To       string    `json:"to"`
	Epoch    uint64    `json:"epoch"` // of the customer before the move
	State    MoveState `json:"state"`
	End      uint64    `json:"end"`      // Switched: end of the source's log
	Mover    string    `json:"mover"`    // who works on it
	Lease    time.Time `json:"lease"`    // until then nobody else may
	CleanAt  time.Time `json:"clean_at"` // Cleaning: when the source's rows may go
	Why      string    `json:"why,omitempty"`
}

// CellStatus is what the placement knows about a cell. Sizes are in requests
// per second.
type CellStatus struct {
	Name      string   `json:"name"`
	URLs      []string `json:"urls"`
	Max       float64  `json:"max"` // tested maximum, with the reserve taken off
	Used      float64  `json:"used"`
	Customers int      `json:"customers"`
}

// MapStore is the control plane's database. It is safe for concurrent use.
type MapStore struct {
	clock  Clock
	seal   *KeyRing
	lease  time.Duration
	safety time.Duration

	mu     sync.Mutex
	m      Map
	sizes  map[string]float64
	max    map[string]float64
	moves  []*Move // moves[i] has ID i+1
	sealed []byte  // the map as it is sent out; nil after a change
}

// NewMapStore creates an empty store. A mover that says nothing for lease
// may be replaced; the rows of a customer that has left are kept for safety.
// The time of its birth is the generation of its maps. A real store keeps
// that number next to the map, and gets a new one only when it starts from
// nothing or from a backup.
func NewMapStore(clock Clock, seal *KeyRing, lease, safety time.Duration) *MapStore {
	return &MapStore{clock: clock, seal: seal, lease: lease, safety: safety,
		m: Map{Generation: uint64(clock.Now().UnixMilli()), Cells: map[string][]string{}, Customers: map[string]Entry{}}, sizes: map[string]float64{}, max: map[string]float64{}}
}

func (s *MapStore) changed() {
	s.m.Version++
	s.sealed = nil
}

// Sealed returns the signed map, or nil if the caller has it already: this
// version, or a later one, of this generation. A caller with a map of another
// generation gets the map in any case and decides for itself.
func (s *MapStore) Sealed(generation, after uint64) []byte {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.m.Generation == generation && s.m.Version <= after {
		return nil
	}
	if s.sealed == nil {
		s.sealed = sealMap(s.seal, s.m)
	}
	return s.sealed
}

// Entry returns a customer's line in the map.
func (s *MapStore) Entry(customer string) (Entry, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	e, ok := s.m.Customers[customer]
	return e, ok
}

// AddCell makes a cell known. Its size limit must have been tested. Adding
// the same cell again changes nothing.
func (s *MapStore) AddCell(name string, urls []string, limit float64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.m.Cells[name]) == 0 {
		s.m.Cells[name], s.max[name] = urls, limit
		s.changed()
	}
}

// used is what each cell has promised: its customers, and those on their way.
// One walk over the customers serves all cells.
func (s *MapStore) used() (sum map[string]float64, customers map[string]int) {
	sum, customers = map[string]float64{}, map[string]int{}
	for c, e := range s.m.Customers {
		sum[e.Cell] += s.sizes[c]
		customers[e.Cell]++
	}
	for _, m := range s.moves {
		if m.State.beforeSwitch() {
			sum[m.To] += s.sizes[m.Customer]
		}
	}
	return sum, customers
}

// Cells lists the cells by name.
func (s *MapStore) Cells() []CellStatus {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.cells()
}

func (s *MapStore) cells() []CellStatus {
	var out []CellStatus
	used, customers := s.used()
	for name, urls := range s.m.Cells {
		out = append(out, CellStatus{name, urls, s.max[name], used[name], customers[name]})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}

// Place puts a new customer into the cell with the most room. A customer
// that has a place keeps it. ErrFull means that a new cell is needed first.
func (s *MapStore) Place(customer string, size float64) (Entry, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if e, ok := s.m.Customers[customer]; ok {
		return e, nil
	}
	if !name.MatchString(customer) || !(size > 0) {
		return Entry{}, fmt.Errorf("%w: a simple name and a size are needed", ErrBadRequest)
	}
	best, room, largest := "", 0.0, 0.0
	for _, c := range s.cells() {
		largest = max(largest, c.Max)
		if free := c.Max - c.Used; free >= size && free > room {
			best, room = c.Name, free
		}
	}
	if best == "" {
		if largest > 0 && size > largest {
			return Entry{}, ErrTooBig
		}
		return Entry{}, ErrFull
	}
	e := Entry{best, 1}
	s.m.Customers[customer], s.sizes[customer] = e, size
	s.changed()
	return e, nil
}

// Begin writes a new move into the journal. One customer has one move at a
// time, and the target must have room.
func (s *MapStore) Begin(customer, to, mover string) (Move, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	e, ok := s.m.Customers[customer]
	if !ok {
		return Move{}, ErrNoCustomer
	}
	if len(s.m.Cells[to]) == 0 || to == e.Cell {
		return Move{}, fmt.Errorf("%w: %s cannot move from %s to %q", ErrBadRequest, customer, e.Cell, to)
	}
	for _, m := range s.moves {
		if m.Customer == customer && m.State != Cleaning && m.State != Done && m.State != Aborted {
			return Move{}, fmt.Errorf("%w: move %d of %s is not finished", ErrState, m.ID, customer)
		}
	}
	if used, _ := s.used(); s.max[to]-used[to] < s.sizes[customer] {
		return Move{}, fmt.Errorf("%w: %s", ErrFull, to)
	}
	m := &Move{ID: uint64(len(s.moves) + 1), Term: 1, Customer: customer, From: e.Cell, To: to, Epoch: e.Epoch, State: Copying,
		Mover: mover, Lease: s.clock.Now().Add(s.lease)}
	s.moves = append(s.moves, m)
	return *m, nil
}

// Moves returns the moves that somebody still has to work on.
func (s *MapStore) Moves() []Move {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := []Move{}
	for _, m := range s.moves {
		if m.State != Done && m.State != Aborted {
			out = append(out, *m)
		}
	}
	return out
}

// Move returns the journal entry of a move.
func (s *MapStore) Move(id uint64) (Move, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if id == 0 || id > uint64(len(s.moves)) {
		return Move{}, fmt.Errorf("%w: no move %d", ErrBadRequest, id)
	}
	return *s.moves[id-1], nil
}

// TakeOver gives a move to another mover, once the lease of the last one has
// ended. The last one may only be slow. The new term keeps it out, here and
// in the cells.
func (s *MapStore) TakeOver(id uint64, mover string) (Move, error) {
	if _, err := s.Move(id); err != nil {
		return Move{}, err
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	m, now := s.moves[id-1], s.clock.Now()
	if m.State == Done || m.State == Aborted || now.Before(m.Lease) {
		return Move{}, fmt.Errorf("%w: move %d is finished or somebody works on it", ErrState, id)
	}
	m.Term++
	m.Mover, m.Lease = mover, now.Add(s.lease)
	return *m, nil
}

// held finds the move of a mover that is still in charge. The caller holds
// the lock.
func (s *MapStore) held(id, term uint64) (*Move, error) {
	if id == 0 || id > uint64(len(s.moves)) || s.moves[id-1].Term != term {
		return nil, ErrStaleMover
	}
	m := s.moves[id-1]
	m.Lease = s.clock.Now().Add(s.lease)
	return m, nil
}

// LetGo ends the lease of a mover that cannot go on, so that the next try
// need not wait for it.
func (s *MapStore) LetGo(id, term uint64) (Move, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	m, err := s.held(id, term)
	if err != nil {
		return Move{}, err
	}
	m.Lease = s.clock.Now()
	return *m, nil
}

// Advance writes down that the next step starts. Writing the state that is
// there already only renews the lease.
func (s *MapStore) Advance(id, term uint64, to MoveState) (Move, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	m, err := s.held(id, term)
	if err != nil {
		return Move{}, err
	}
	allowed := m.State == to
	for _, x := range next[m.State] {
		allowed = allowed || x == to
	}
	if !allowed {
		return Move{}, fmt.Errorf("%w: from %s to %s", ErrState, m.State, to)
	}
	if to == Cleaning && m.State != to {
		m.CleanAt = s.clock.Now().Add(s.safety)
		m.Lease = s.clock.Now() // what is left can be done by anybody
	}
	m.State = to
	return *m, nil
}

// Switch is the single point of no return: the customer belongs to the
// target from this commit on. It is a compare-and-set. The move must still
// be in the hands of the caller, not called off, and the map at the epoch
// from which the move started. If the answer gets lost, asking again gives
// the same answer.
func (s *MapStore) Switch(id, term, end uint64) (Move, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	m, err := s.held(id, term)
	switch {
	case err != nil:
		return Move{}, err
	case m.State == Switched && m.End == end:
		return *m, nil
	case m.State != Switching || s.m.Customers[m.Customer] != Entry{m.From, m.Epoch}:
		return Move{}, fmt.Errorf("%w: move %d is %s", ErrState, id, m.State)
	}
	s.m.Customers[m.Customer] = Entry{m.To, m.Epoch + 1}
	s.changed()
	m.State, m.End = Switched, end
	return *m, nil
}

// Abort calls a move off. After it, no Switch of this move can succeed, also
// not one that is still on its way. Only then may the source be opened.
func (s *MapStore) Abort(id, term uint64, why string) (Move, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	m, err := s.held(id, term)
	switch {
	case err != nil:
		return Move{}, err
	case m.State.beforeSwitch():
		m.State, m.Why = Aborting, why
	case m.State != Aborting:
		return Move{}, ErrSwitched
	}
	return *m, nil
}

// storeCall is the body of the calls to the store.
type storeCall struct {
	ID       uint64    `json:"id,omitempty"`
	Term     uint64    `json:"term,omitempty"`
	End      uint64    `json:"end,omitempty"`
	State    MoveState `json:"state,omitempty"`
	Why      string    `json:"why,omitempty"`
	Mover    string    `json:"mover,omitempty"`
	Customer string    `json:"customer,omitempty"`
	To       string    `json:"to,omitempty"`
	Size     float64   `json:"size,omitempty"`
	// The map that a router has already.
	Generation uint64 `json:"generation,omitempty"`
	After      uint64 `json:"after,omitempty"`
}

// storeName is the receiver in signed calls to the store.
const storeName = "map-store"

// handler serves the store: the map for routers, who sign with the hop key,
// and everything else for the control plane.
func (s *MapStore) handler(hop, control signer) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /control/map", controlHandler(hop, storeName, func(_ context.Context, q storeCall) ([]byte, error) { return s.Sealed(q.Generation, q.After), nil }))
	mux.HandleFunc("POST /control/cells", controlHandler(control, storeName, func(context.Context, storeCall) ([]CellStatus, error) { return s.Cells(), nil }))
	mux.HandleFunc("POST /control/moves", controlHandler(control, storeName, func(context.Context, storeCall) ([]Move, error) { return s.Moves(), nil }))
	mux.HandleFunc("POST /control/place", controlHandler(control, storeName, func(_ context.Context, q storeCall) (Entry, error) { return s.Place(q.Customer, q.Size) }))
	move := func(op string, f func(q storeCall) (Move, error)) {
		mux.HandleFunc("POST /control/"+op, controlHandler(control, storeName, func(_ context.Context, q storeCall) (Move, error) { return f(q) }))
	}
	move("begin", func(q storeCall) (Move, error) { return s.Begin(q.Customer, q.To, q.Mover) })
	move("move", func(q storeCall) (Move, error) { return s.Move(q.ID) })
	move("take-over", func(q storeCall) (Move, error) { return s.TakeOver(q.ID, q.Mover) })
	move("let-go", func(q storeCall) (Move, error) { return s.LetGo(q.ID, q.Term) })
	move("advance", func(q storeCall) (Move, error) { return s.Advance(q.ID, q.Term, q.State) })
	move("switch", func(q storeCall) (Move, error) { return s.Switch(q.ID, q.Term, q.End) })
	move("abort", func(q storeCall) (Move, error) { return s.Abort(q.ID, q.Term, q.Why) })
	return mux
}
