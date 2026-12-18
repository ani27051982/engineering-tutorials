// The durable side: an op log per document plus periodic snapshots, and the
// sharing settings (ACL). In production this is a replicated database or
// log service (one row or record per operation, keyed by document and
// revision); here it is in memory but shared by every document server, so
// it survives the crash of any of them, which is all the lesson needs.
//
// Two rules make failover safe:
//
//   - Conditional append: an entry for revision N is accepted only if the
//     log ends at N-1. Two owners can never both write revision N.
//   - Fencing: every append carries the writer's lease epoch, and the log
//     rejects an epoch lower than the highest it has seen. An old owner that
//     was paused or partitioned and still believes it owns the document is
//     refused on its first write after the new owner's.
//
// Unfenced mode switches both off, for the split-brain demonstration.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"encoding/json"
	"errors"
	"fmt"
	"sort"
	"sync"
	"time"
)

// Snapshot is the full text of a document at one revision.
type Snapshot struct {
	Rev  int               `json:"rev"`
	Text string            `json:"text"`
	At   time.Time         `json:"at"`
	Seen map[string][2]int `json:"-"` // client -> {last seq, its revision}
}

var (
	ErrExists    = errors.New("document already exists")
	ErrNotFound  = errors.New("document not found")
	ErrFenced    = errors.New("stale lease epoch: fenced")
	ErrConflict  = errors.New("log does not end at the previous revision")
	ErrStoreDown = errors.New("op log unavailable")
)

type docLog struct {
	entries   []Entry // entries[i].Rev == trimmedTo+i+1
	trimmedTo int
	epoch     uint64
	snaps     []Snapshot
	acl       map[string]Role
	comments  []Comment
}

// Comment is anchored at a position in the text at revision Rev.
type Comment struct {
	ID   int    `json:"id"`
	User string `json:"user"`
	Text string `json:"text"`
	Pos  int    `json:"pos"`
	Rev  int    `json:"rev"`
}

func (l *docLog) lastRev() int { return l.trimmedTo + len(l.entries) }

// Store is the op log, snapshot store and ACL store.
type Store struct {
	mu       sync.Mutex
	docs     map[string]*docLog
	unfenced bool
	failNext int

	appends, entries, bytes int
}

// NewStore creates an empty store. unfenced switches off conditional
// appends and epoch fencing (the split-brain bug).
func NewStore(unfenced bool) *Store {
	return &Store{docs: map[string]*docLog{}, unfenced: unfenced}
}

// Create stores a new document at revision 0 with owner as its owner.
func (s *Store) Create(doc, owner, text string, at time.Time) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.docs[doc]; ok {
		return ErrExists
	}
	s.docs[doc] = &docLog{snaps: []Snapshot{{Rev: 0, Text: text, At: at}}, acl: map[string]Role{owner: RoleOwner}}
	return nil
}

// Exists reports whether a document exists.
func (s *Store) Exists(doc string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	_, ok := s.docs[doc]
	return ok
}

// Docs lists every document id, sorted.
func (s *Store) Docs() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]string, 0, len(s.docs))
	for d := range s.docs {
		out = append(out, d)
	}
	sort.Strings(out)
	return out
}

// FailNextAppends makes the next n appends fail with ErrStoreDown (an
// outage of the log service).
func (s *Store) FailNextAppends(n int) {
	s.mu.Lock()
	s.failNext = n
	s.mu.Unlock()
}

func (s *Store) get(doc string) (*docLog, error) {
	l, ok := s.docs[doc]
	if !ok {
		return nil, ErrNotFound
	}
	return l, nil
}

// Append adds entries to a document's log under a lease epoch.
func (s *Store) Append(doc string, epoch uint64, entries ...Entry) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	l, err := s.get(doc)
	if err != nil {
		return err
	}
	if s.failNext > 0 {
		s.failNext--
		return ErrStoreDown
	}
	if !s.unfenced {
		if epoch < l.epoch {
			return fmt.Errorf("%w: epoch %d, log has seen %d", ErrFenced, epoch, l.epoch)
		}
		if len(entries) > 0 && entries[0].Rev != l.lastRev()+1 {
			return fmt.Errorf("%w: log ends at %d, entry is %d", ErrConflict, l.lastRev(), entries[0].Rev)
		}
	}
	if epoch > l.epoch {
		l.epoch = epoch
	}
	for _, e := range entries {
		l.entries = append(l.entries, e)
		data, _ := json.Marshal(e)
		s.bytes += len(data)
	}
	s.appends++
	s.entries += len(entries)
	return nil
}

// ReadFrom returns the entries after revision afterRev.
func (s *Store) ReadFrom(doc string, afterRev int) ([]Entry, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	l, err := s.get(doc)
	if err != nil {
		return nil, err
	}
	if afterRev < l.trimmedTo {
		return nil, fmt.Errorf("%w: log starts after %d", ErrTooOld, l.trimmedTo)
	}
	if afterRev >= l.lastRev() {
		return nil, nil
	}
	return append([]Entry(nil), l.entries[afterRev-l.trimmedTo:]...), nil
}

// ReadRange returns the entries with afterRev < Rev <= upTo that are still
// in the log (it starts later if the log was compacted past afterRev).
func (s *Store) ReadRange(doc string, afterRev, upTo int) []Entry {
	s.mu.Lock()
	defer s.mu.Unlock()
	l, ok := s.docs[doc]
	if !ok {
		return nil
	}
	afterRev = max(afterRev, l.trimmedTo)
	upTo = min(upTo, l.lastRev())
	if upTo <= afterRev {
		return nil
	}
	return append([]Entry(nil), l.entries[afterRev-l.trimmedTo:upTo-l.trimmedTo]...)
}

// LastRev returns the last logged revision.
func (s *Store) LastRev(doc string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l, ok := s.docs[doc]; ok {
		return l.lastRev()
	}
	return -1
}

// Epoch returns the highest lease epoch the log has seen for doc.
func (s *Store) Epoch(doc string) uint64 {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l, ok := s.docs[doc]; ok {
		return l.epoch
	}
	return 0
}

// SaveSnapshot stores a snapshot (fenced like Append).
func (s *Store) SaveSnapshot(doc string, epoch uint64, snap Snapshot) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	l, err := s.get(doc)
	if err != nil {
		return err
	}
	if !s.unfenced && epoch < l.epoch {
		return ErrFenced
	}
	if n := len(l.snaps); n > 0 && l.snaps[n-1].Rev >= snap.Rev {
		return nil
	}
	l.snaps = append(l.snaps, snap)
	return nil
}

// Latest returns the newest snapshot.
func (s *Store) Latest(doc string) (Snapshot, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	l, err := s.get(doc)
	if err != nil {
		return Snapshot{}, err
	}
	return l.snaps[len(l.snaps)-1], nil
}

// Snapshots lists every snapshot (the version history), oldest first.
func (s *Store) Snapshots(doc string) []Snapshot {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l, ok := s.docs[doc]; ok {
		return append([]Snapshot(nil), l.snaps...)
	}
	return nil
}

// Load returns what a new owner needs: the newest snapshot and the log
// after it.
func (s *Store) Load(doc string) (Snapshot, []Entry, error) {
	snap, err := s.Latest(doc)
	if err != nil {
		return Snapshot{}, nil, err
	}
	tail, err := s.ReadFrom(doc, snap.Rev)
	return snap, tail, err
}

// TextAt rebuilds the text at revision rev from the newest snapshot at or
// before it plus the log (ErrTooOld if the log needed was compacted away).
func (s *Store) TextAt(doc string, rev int) (string, error) {
	s.mu.Lock()
	l, err := s.get(doc)
	if err != nil {
		s.mu.Unlock()
		return "", err
	}
	if rev < 0 || rev > l.lastRev() {
		s.mu.Unlock()
		return "", fmt.Errorf("%w: revision %d", ErrNotFound, rev)
	}
	var base Snapshot
	for _, sn := range l.snaps {
		if sn.Rev <= rev {
			base = sn
		}
	}
	if base.Rev < l.trimmedTo && base.Rev != rev {
		s.mu.Unlock()
		return "", fmt.Errorf("%w: revision %d is between kept snapshots", ErrTooOld, rev)
	}
	var ops []Op
	for r := base.Rev + 1; r <= rev; r++ {
		ops = append(ops, l.entries[r-l.trimmedTo-1].Op)
	}
	s.mu.Unlock()
	text := []rune(base.Text)
	for _, op := range ops {
		if text, err = ApplyRunes(text, op); err != nil {
			return "", err
		}
	}
	return string(text), nil
}

// Compact drops log entries up to revision upTo; a snapshot at or after
// upTo must exist. It returns the number of entries dropped.
func (s *Store) Compact(doc string, upTo int) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	l, ok := s.docs[doc]
	if !ok || upTo <= l.trimmedTo || l.snaps[len(l.snaps)-1].Rev < upTo {
		return 0
	}
	if upTo > l.lastRev() {
		upTo = l.lastRev()
	}
	n := upTo - l.trimmedTo
	l.entries = append([]Entry(nil), l.entries[n:]...)
	l.trimmedTo = upTo
	return n
}

// LogStats returns the entries kept in the log and the first kept revision.
func (s *Store) LogStats(doc string) (kept, trimmedTo int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l, ok := s.docs[doc]; ok {
		return len(l.entries), l.trimmedTo
	}
	return 0, 0
}

// Totals returns appends (write calls), entries written and their JSON bytes.
func (s *Store) Totals() (appends, entries, bytes int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.appends, s.entries, s.bytes
}

// SetRole changes a user's role on a document (RoleNone removes it).
func (s *Store) SetRole(doc, user string, r Role) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	l, err := s.get(doc)
	if err != nil {
		return err
	}
	if r == RoleNone {
		delete(l.acl, user)
	} else {
		l.acl[user] = r
	}
	return nil
}

// RoleOf returns a user's role on a document.
func (s *Store) RoleOf(doc, user string) Role {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l, ok := s.docs[doc]; ok {
		return l.acl[user]
	}
	return RoleNone
}

// PutComments replaces a document's comments (anchors re-based by the owner).
func (s *Store) PutComments(doc string, cs []Comment) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	l, err := s.get(doc)
	if err != nil {
		return err
	}
	l.comments = append([]Comment(nil), cs...)
	return nil
}

// Comments returns a document's stored comments.
func (s *Store) Comments(doc string) []Comment {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l, ok := s.docs[doc]; ok {
		return append([]Comment(nil), l.comments...)
	}
	return nil
}
