// The routing table for long-lived connections (WebSockets and other
// upgraded connections). A connection is pinned by nature: once the TCP
// connection is open, every frame goes to the backend that accepted it. The
// table answers the other question: which backend holds this user's
// connection right now, so a message for the user (a chat message, a
// notification) can be pushed to that backend, and how many connections a
// node still has while it drains.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"sort"
	"sync"
	"time"
)

// Conn is one open long-lived connection.
type Conn struct {
	ID    string    `json:"id"`
	User  string    `json:"user"`
	Node  string    `json:"node"`
	Since time.Time `json:"since"`
}

// ConnTable maps users to their open connections. A user may have several
// (two tabs, a phone and a laptop). Safe for concurrent use.
type ConnTable struct {
	mu     sync.Mutex
	byID   map[string]Conn
	byUser map[string]map[string]struct{}
}

// NewConnTable returns an empty table.
func NewConnTable() *ConnTable {
	return &ConnTable{byID: map[string]Conn{}, byUser: map[string]map[string]struct{}{}}
}

// Add records an open connection.
func (t *ConnTable) Add(c Conn) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.byID[c.ID] = c
	if t.byUser[c.User] == nil {
		t.byUser[c.User] = map[string]struct{}{}
	}
	t.byUser[c.User][c.ID] = struct{}{}
}

// Remove forgets a closed connection.
func (t *ConnTable) Remove(id string) {
	t.mu.Lock()
	defer t.mu.Unlock()
	c, ok := t.byID[id]
	if !ok {
		return
	}
	delete(t.byID, id)
	delete(t.byUser[c.User], id)
	if len(t.byUser[c.User]) == 0 {
		delete(t.byUser, c.User)
	}
}

// Lookup returns the user's open connections, oldest first.
func (t *ConnTable) Lookup(user string) []Conn {
	t.mu.Lock()
	defer t.mu.Unlock()
	var out []Conn
	for id := range t.byUser[user] {
		out = append(out, t.byID[id])
	}
	sort.Slice(out, func(i, j int) bool {
		if !out[i].Since.Equal(out[j].Since) {
			return out[i].Since.Before(out[j].Since)
		}
		return out[i].ID < out[j].ID
	})
	return out
}

// PerNode returns the number of open connections per node.
func (t *ConnTable) PerNode() map[string]int {
	t.mu.Lock()
	defer t.mu.Unlock()
	out := map[string]int{}
	for _, c := range t.byID {
		out[c.Node]++
	}
	return out
}

// OnNode returns the connections held by one node, sorted by id.
func (t *ConnTable) OnNode(node string) []Conn {
	t.mu.Lock()
	defer t.mu.Unlock()
	var out []Conn
	for _, c := range t.byID {
		if c.Node == node {
			out = append(out, c)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

// Len returns the number of open connections.
func (t *ConnTable) Len() int {
	t.mu.Lock()
	defer t.mu.Unlock()
	return len(t.byID)
}
