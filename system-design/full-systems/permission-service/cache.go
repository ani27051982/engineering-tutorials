// The answer cache of a check server. An answer belongs to a question and a
// version: "ann may view doc:readme, at version 812". Such an answer never
// becomes wrong, so nothing has to be deleted when permissions change; new
// checks simply ask about a newer version.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"container/list"
	"sync"
	"time"
)

// lru is a map that forgets the entry used longest ago when it is full. It
// is not safe for concurrent use; its owner has a lock already.
type lru[K comparable, V any] struct {
	max   int
	order *list.List // front: used last
	items map[K]*list.Element
}

type lruItem[K comparable, V any] struct {
	key   K
	value V
}

func newLRU[K comparable, V any](max int) *lru[K, V] {
	return &lru[K, V]{max: max, order: list.New(), items: map[K]*list.Element{}}
}

func (c *lru[K, V]) get(k K) (v V, ok bool) {
	e, ok := c.items[k]
	if !ok {
		return v, false
	}
	c.order.MoveToFront(e)
	return e.Value.(*lruItem[K, V]).value, true
}

func (c *lru[K, V]) put(k K, v V) {
	if e, ok := c.items[k]; ok {
		e.Value.(*lruItem[K, V]).value = v
		c.order.MoveToFront(e)
		return
	}
	c.items[k] = c.order.PushFront(&lruItem[K, V]{k, v})
	if c.order.Len() > c.max {
		last := c.order.Back()
		c.order.Remove(last)
		delete(c.items, last.Value.(*lruItem[K, V]).key)
	}
}

// Ask is one question: does User have the relation Set.Relation to
// Set.Object?
type Ask struct {
	Set  Subject
	User Object
}

// Answer is a complete answer to an Ask at one version. Errors are not
// answers and never get here.
type Answer struct {
	Allowed bool
	Snap    Snapshot // evaluated at this version, known to be the newest at this moment
	Why     *Why
	stored  time.Time
}

// versionsPerAsk bounds how many versions of one answer are kept: the
// current rounded version, the one before, and a few tokens newer than both.
const versionsPerAsk = 4

// AnswerCache holds answers, at most max questions with a few versions each.
// It is safe for concurrent use.
type AnswerCache struct {
	clock Clock
	// IgnoreVersion turns this into an ordinary cache with a time to live:
	// any answer for the question will do, whatever its version. It exists
	// to show what goes wrong then; see example 2.
	IgnoreVersion time.Duration

	mu    sync.Mutex
	items *lru[Ask, []Answer]
}

// NewAnswerCache creates a cache for max questions.
func NewAnswerCache(clock Clock, max int) *AnswerCache {
	return &AnswerCache{clock: clock, items: newLRU[Ask, []Answer](max)}
}

// Get returns the answer at exactly version v.
func (c *AnswerCache) Get(q Ask, v Version) (Answer, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	answers, _ := c.items.get(q)
	for _, a := range answers {
		if a.Snap.Version == v || c.IgnoreVersion > 0 && c.clock.Now().Sub(a.stored) < c.IgnoreVersion {
			return a, true
		}
	}
	return Answer{}, false
}

// Newest returns the newest answer at version low or later. It is the
// fallback while the store does not answer: older than usual, but never
// older than the caller's token.
func (c *AnswerCache) Newest(q Ask, low Version) (Answer, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	answers, _ := c.items.get(q)
	if len(answers) == 0 || answers[0].Snap.Version < low {
		return Answer{}, false
	}
	return answers[0], true
}

// Put stores a complete answer. Answers of one question stay sorted, newest
// version first, and the oldest is dropped when there are too many.
func (c *AnswerCache) Put(q Ask, a Answer) {
	a.stored = c.clock.Now()
	c.mu.Lock()
	defer c.mu.Unlock()
	old, _ := c.items.get(q)
	answers := make([]Answer, 0, len(old)+1)
	for _, o := range old {
		if o.Snap.Version > a.Snap.Version {
			answers = append(answers, o)
		}
	}
	answers = append(answers, a)
	for _, o := range old {
		if o.Snap.Version < a.Snap.Version {
			answers = append(answers, o)
		}
	}
	c.items.put(q, answers[:min(len(answers), versionsPerAsk)])
}

// Len returns the number of questions in the cache.
func (c *AnswerCache) Len() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.items.order.Len()
}
