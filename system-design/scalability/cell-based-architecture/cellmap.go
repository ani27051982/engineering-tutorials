// The map: which cell has which customer. Everything a router believes comes
// from here, so a router looks at a new map with suspicion: a map that is
// not signed, cannot be read, is empty, is not newer than the current one or
// names a cell that it does not describe is refused, and the router goes on
// with the one it has.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
)

// Entry is one customer's line in the map. The epoch grows by one with every
// move.
type Entry struct {
	Cell  string `json:"cell"`
	Epoch uint64 `json:"epoch"`
}

// Map is the whole map in one version. Versions count the changes that one
// map store has made. A store that starts from nothing counts from 1 again,
// so it also has a generation, and a later generation beats any version.
// Without it, a router with a copy on disk from the last store would wait for
// a version that the new one may reach much later, or never.
type Map struct {
	Generation uint64              `json:"generation"`
	Version    uint64              `json:"version"`
	Cells      map[string][]string `json:"cells"` // name to server URLs
	Customers  map[string]Entry    `json:"customers"`
}

// newer reports whether a map comes after the one of that generation and
// version.
func (m Map) newer(generation, version uint64) bool {
	return m.Generation > generation || m.Generation == generation && m.Version > version
}

// check reports what is wrong with a map that would follow the current one.
func (m Map) check(current Map) error {
	switch {
	case !m.newer(current.Generation, current.Version):
		return fmt.Errorf("version %d of store %d is not newer than %d of store %d", m.Version, m.Generation, current.Version, current.Generation)
	case len(m.Cells) == 0 || len(m.Customers) == 0:
		return errors.New("the map is empty")
	}
	for customer, e := range m.Customers {
		if len(m.Cells[e.Cell]) == 0 {
			return fmt.Errorf("customer %s is in cell %q, which has no servers here", customer, e.Cell)
		}
		if e.Epoch == 0 {
			return fmt.Errorf("customer %s has no epoch", customer)
		}
	}
	return nil
}

// sealMap writes a map as one signed text: the signature in the first line,
// JSON below it. The same bytes travel to the routers and lie on their disks.
func sealMap(ring *KeyRing, m Map) []byte {
	body, _ := json.Marshal(m) // plain maps of text and numbers
	return append([]byte(ring.Sign(hexSum(body))+"\n"), body...)
}

// openMap reads what sealMap has written.
func openMap(ring *KeyRing, text []byte) (Map, error) {
	var m Map
	signature, body, _ := strings.Cut(string(text), "\n")
	sum, err := ring.Open(signature)
	if err != nil || sum != hexSum([]byte(body)) {
		return m, errors.New("the map is not signed, or it is damaged")
	}
	return m, json.Unmarshal([]byte(body), &m)
}

// MapCache is a router's own map: in memory, and as a copy on disk that a
// restarted router starts from. It is safe for concurrent use.
type MapCache struct {
	ring *KeyRing
	path string // empty: no copy on disk

	mu      sync.RWMutex
	m       Map
	hints   map[string]Entry // newer than m, learned from cells
	unsaved []byte           // the map in use, if the copy on disk is older
	refused int
	last    string // why the last refused map was refused
	source  string // "map store" or "disk"
}

// errNotSaved means that the map is in use and its copy on disk is old.
var errNotSaved = errors.New("the copy of the map on disk could not be written")

// NewMapCache creates a cache and loads the copy at path, if there is a good
// one.
func NewMapCache(ring *KeyRing, path string) *MapCache {
	c := &MapCache{ring: ring, path: path, hints: map[string]Entry{}}
	if text, err := os.ReadFile(path); err == nil {
		_ = c.accept(text, "disk") // a damaged copy is counted and not used
	}
	return c
}

// Offer checks a map from the map store, uses it and writes it to disk. A
// refused map changes nothing.
func (c *MapCache) Offer(text []byte) error {
	if err := c.accept(text, "map store"); err != nil {
		return err
	}
	return c.save()
}

// save writes the map in use to disk, unless it is there already. After an
// error the next call tries again. A router calls it from one task only.
func (c *MapCache) save() error {
	c.mu.RLock()
	text := c.unsaved
	c.mu.RUnlock()
	if c.path == "" || text == nil {
		return nil
	}
	if err := replaceFile(c.path, text); err != nil {
		return fmt.Errorf("%w: %v", errNotSaved, err)
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.unsaved = nil
	return nil
}

func (c *MapCache) accept(text []byte, source string) error {
	m, err := openMap(c.ring, text)
	c.mu.Lock()
	defer c.mu.Unlock()
	if err == nil {
		err = m.check(c.m)
	}
	if err != nil {
		c.refused++
		c.last = err.Error()
		return fmt.Errorf("map refused: %w", err)
	}
	if source != "disk" {
		c.unsaved = text
	}
	another := m.Generation != c.m.Generation // whose epochs have nothing to do with ours
	c.m, c.source = m, source
	for customer, h := range c.hints {
		if another || h.Epoch <= m.Customers[customer].Epoch {
			delete(c.hints, customer)
		}
	}
	return nil
}

// replaceFile writes a file in such a way that a crash leaves either the old
// or the new content, never half of it.
func replaceFile(path string, text []byte) error {
	f, err := os.CreateTemp(filepath.Dir(path), ".map-*")
	if err != nil {
		return err
	}
	_, err = f.Write(text)
	err = errors.Join(err, f.Sync(), f.Close())
	if err == nil {
		err = os.Rename(f.Name(), path)
	}
	if err != nil {
		_ = os.Remove(f.Name())
	}
	return err
}

// Learn takes over what a cell said about a customer who has left it. The
// answer of a cell is no authority. It can only send the call to another
// cell of the map, which refuses customers that it does not own.
func (c *MapCache) Learn(customer string, e Entry) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	known := c.entry(customer)
	if e.Cell == "" {
		e.Cell = known.Cell // the same cell at a new epoch
	}
	if len(c.m.Cells[e.Cell]) == 0 || e.Epoch <= known.Epoch {
		return false
	}
	c.hints[customer] = e
	return true
}

func (c *MapCache) entry(customer string) Entry {
	if h, ok := c.hints[customer]; ok {
		return h
	}
	return c.m.Customers[customer]
}

// Lookup returns a customer's cell and the URLs of its servers.
func (c *MapCache) Lookup(customer string) (e Entry, urls []string, err error) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	if c.m.Version == 0 {
		return e, nil, ErrNoMap
	}
	e = c.entry(customer)
	if e.Epoch == 0 {
		return e, nil, ErrNoCustomer
	}
	return e, c.m.Cells[e.Cell], nil
}

// MapStatus describes a router's map.
type MapStatus struct {
	Generation uint64 `json:"generation"`
	Version    uint64 `json:"version"`
	Source     string `json:"source"`
	Customers  int    `json:"customers"`
	Cells      int    `json:"cells"`
	Refused    int    `json:"refused"`
	Last       string `json:"last_refusal,omitempty"`
}

// Status returns the state of the cache.
func (c *MapCache) Status() MapStatus {
	c.mu.RLock()
	defer c.mu.RUnlock()
	return MapStatus{c.m.Generation, c.m.Version, c.source, len(c.m.Customers), len(c.m.Cells), c.refused, c.last}
}
