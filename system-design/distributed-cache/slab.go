// Memory-bounded storage for one node: memcached-style slab classes, a
// per-class LRU, large items stored as chains of chunks, and optional page
// reassignment ("automove") between classes.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"container/list"
	"errors"
	"fmt"
	"sort"
)

// ErrTooLarge is returned for an item bigger than MemoryConfig.MaxItemBytes.
// Big values belong in object storage (with the cache holding a pointer),
// or must be compressed or split by the application.
var ErrTooLarge = errors.New("dcache: item too large")

// ErrOutOfMemory is returned when an item's size class has no memory and
// none can be taken from anywhere: every page belongs to other classes and
// page reassignment (Automove) is off. This is memcached's "slab
// calcification": plenty of memory overall, none for this size.
var ErrOutOfMemory = errors.New("dcache: out of memory for this item size")

// ErrStaleVersion is returned by Store.Put when the key already holds a
// newer version.
var ErrStaleVersion = errors.New("dcache: stale version")

// ItemOverhead is the bytes every item costs besides its key and value:
// the header holding version, expiry, flags and the LRU links. Memcached's
// item header is about 48 to 56 bytes on 64-bit builds.
const ItemOverhead = 48

// MemoryConfig bounds a store by bytes, the way memcached does.
//
// Memory is cut into pages (PageBytes). A page is handed to one size class
// the first time that class needs room, and is cut into equal chunks of the
// class's size. An item goes into the smallest class whose chunk fits it,
// so a 100-byte item in a 120-byte chunk wastes 20 bytes: internal
// fragmentation, at most about GrowthFactor - 1 of the item (25% by
// default) between two classes, more for items far below MinChunk and for
// large items, which take whole half-page chunks.
// When a class is full it evicts from its own LRU, not the global one.
type MemoryConfig struct {
	// MaxBytes is the memory available for items (default 64 MiB). It is
	// used in whole pages.
	MaxBytes int64
	// PageBytes is the unit handed to size classes (default 1 MiB, or
	// MaxBytes if that is smaller).
	PageBytes int64
	// MinChunk is the smallest chunk size (default 96 bytes).
	MinChunk int64
	// GrowthFactor is the ratio between neighbouring chunk sizes
	// (default 1.25, memcached's -f).
	GrowthFactor float64
	// MaxItemBytes is the largest item accepted, overhead included
	// (default PageBytes). Items above half a page are "large": they are
	// stored as a chain of half-page chunks, as memcached 1.4.29+ does
	// with slab_chunk_max, so a 900 KB value takes two 512 KB chunks
	// instead of a whole page of its own class.
	MaxItemBytes int64
	// Automove lets a class that must evict take a page from the class
	// whose least recently used item is older than its own, so eviction
	// follows global recency again after the mix of value sizes changes.
	// It is off by default: a full store then refuses every item whose
	// class has no page. Turn it on unless the sizes never change.
	Automove bool
}

func (c MemoryConfig) withDefaults() MemoryConfig {
	if c.MaxBytes <= 0 {
		c.MaxBytes = 64 << 20
	}
	if c.PageBytes <= 0 {
		c.PageBytes = 1 << 20
	}
	if c.MinChunk <= 0 {
		c.MinChunk = 96
	}
	if c.GrowthFactor <= 1 {
		c.GrowthFactor = 1.25
	}
	// At least one page, and room in it for the two smallest chunks.
	c.MaxBytes = max(c.MaxBytes, 2*c.MinChunk)
	c.PageBytes = max(min(c.PageBytes, c.MaxBytes), 2*c.MinChunk)
	if c.MaxItemBytes <= 0 {
		c.MaxItemBytes = c.PageBytes
	}
	return c
}

// ItemSize is how many bytes an item needs before rounding to a chunk.
func ItemSize(key, value string) int64 { return int64(len(key)+len(value)) + ItemOverhead }

// SlabClassStats describes one size class.
type SlabClassStats struct {
	ChunkBytes int64 `json:"chunk_bytes"`
	Pages      int64 `json:"pages"`
	UsedChunks int64 `json:"used_chunks"`
	Items      int   `json:"items"`
	Evictions  int   `json:"evictions"`
}

type slabClass struct {
	chunk     int64
	perPage   int64
	pages     int64
	used      int64      // chunks in use
	lru       *list.List // of *slabItem, front = most recently used
	evictions int
}

func (c *slabClass) free() int64 { return c.pages*c.perPage - c.used }

type slabItem struct {
	key    string
	e      Entry
	class  int
	chunks int64
	size   int64  // ItemSize, before rounding
	seen   uint64 // recency sequence number of the last access
}

// slabTable is the byte-bounded entryTable behind NewMemoryStore.
// Not safe for concurrent use; Store holds its lock.
type slabTable struct {
	cfg        MemoryConfig
	classes    []*slabClass
	items      map[string]*list.Element
	freePages  int64
	seq        uint64
	itemBytes  int64 // sum of ItemSize of stored items
	pageMoves  int
	rejected   int
	moveEvicts int // items evicted to free a page for another class
}

func newSlabTable(cfg MemoryConfig) *slabTable {
	cfg = cfg.withDefaults()
	t := &slabTable{cfg: cfg}
	chunkMax := cfg.PageBytes / 2
	for size := cfg.MinChunk; ; {
		size = (size + 7) / 8 * 8 // 8-byte alignment, as memcached does
		if size >= chunkMax {
			break
		}
		t.classes = append(t.classes, &slabClass{chunk: size})
		next := int64(float64(size) * cfg.GrowthFactor)
		if next <= size {
			next = size + 8
		}
		size = next
	}
	t.classes = append(t.classes, &slabClass{chunk: chunkMax})
	t.reset()
	return t
}

func (t *slabTable) reset() {
	for _, c := range t.classes {
		c.perPage = t.cfg.PageBytes / c.chunk
		c.pages, c.used, c.evictions = 0, 0, 0
		c.lru = list.New()
	}
	t.items = map[string]*list.Element{}
	t.freePages = t.cfg.MaxBytes / t.cfg.PageBytes
	t.itemBytes = 0
}

// classFor returns the class index and the number of chunks an item of
// size bytes needs (more than one only for large items).
func (t *slabTable) classFor(size int64) (int, int64) {
	last := len(t.classes) - 1
	i := sort.Search(last, func(i int) bool { return t.classes[i].chunk >= size })
	if i < last {
		return i, 1
	}
	chunk := t.classes[last].chunk
	return last, (size + chunk - 1) / chunk
}

func (t *slabTable) touch(el *list.Element) *slabItem {
	it := el.Value.(*slabItem)
	t.seq++
	it.seen = t.seq
	t.classes[it.class].lru.MoveToFront(el)
	return it
}

func (t *slabTable) get(key string) (Entry, bool) {
	el, ok := t.items[key]
	if !ok {
		return Entry{}, false
	}
	return t.touch(el).e, true
}

func (t *slabTable) peek(key string) (Entry, bool) {
	el, ok := t.items[key]
	if !ok {
		return Entry{}, false
	}
	return el.Value.(*slabItem).e, true
}

func (t *slabTable) remove(key string) bool {
	el, ok := t.items[key]
	if !ok {
		return false
	}
	t.unlink(el)
	return true
}

func (t *slabTable) unlink(el *list.Element) {
	it := el.Value.(*slabItem)
	c := t.classes[it.class]
	c.lru.Remove(el)
	c.used -= it.chunks
	t.itemBytes -= it.size
	delete(t.items, it.key)
}

func (t *slabTable) len() int { return len(t.items) }

// keys returns every key, most recently used first (across classes).
func (t *slabTable) keys() []string {
	all := make([]*slabItem, 0, len(t.items))
	for _, el := range t.items {
		all = append(all, el.Value.(*slabItem))
	}
	sort.Slice(all, func(i, j int) bool { return all[i].seen > all[j].seen })
	out := make([]string, len(all))
	for i, it := range all {
		out[i] = it.key
	}
	return out
}

// put stores e under key, making room in its size class. A rejected item
// (too large, or no memory for its class) also removes any older copy of
// the key: serving the old value after a failed update would be a stale
// read, so memcached unlinks it too.
//
// A tombstone is never refused for lack of memory: if its own class has no
// page it takes chunks of another class. Without that a full cache could
// not remember a delete, and an older write arriving late would be served.
func (t *slabTable) put(key string, e Entry) (int, error) {
	size := ItemSize(key, e.Value)
	if old, ok := t.items[key]; ok {
		t.unlink(old)
	}
	if size > t.cfg.MaxItemBytes {
		t.rejected++
		return 0, fmt.Errorf("%w: %d bytes, limit %d", ErrTooLarge, size, t.cfg.MaxItemBytes)
	}
	ci, chunks := t.classFor(size)
	c := t.classes[ci]
	evicted := 0
	for c.free() < chunks {
		switch {
		case t.freePages > 0:
			t.freePages--
			c.pages++
		case t.cfg.Automove && t.movePage(ci):
		case c.lru.Len() > 0:
			t.unlink(c.lru.Back())
			c.evictions++
			evicted++
		case e.Deleted && t.borrow(size, &ci, &chunks):
			c = t.classes[ci]
		default:
			t.rejected++
			return evicted, fmt.Errorf("%w: %d-byte chunk class has no pages", ErrOutOfMemory, c.chunk)
		}
	}
	t.seq++
	it := &slabItem{key: key, e: e, class: ci, chunks: chunks, size: size, seen: t.seq}
	t.items[key] = c.lru.PushFront(it)
	c.used += chunks
	t.itemBytes += size
	return evicted, nil
}

// borrow finds another class for an item of size bytes whose own class has
// no page: the next larger one that has pages, else the largest smaller one
// (as a chain of its chunks).
func (t *slabTable) borrow(size int64, class *int, chunks *int64) bool {
	fits := func(i int) bool {
		c := t.classes[i]
		need := (size + c.chunk - 1) / c.chunk
		if i == *class || c.pages*c.perPage < need {
			return false
		}
		*class, *chunks = i, need
		return true
	}
	own := *class
	for i := own + 1; i < len(t.classes); i++ {
		if fits(i) {
			return true
		}
	}
	for i := own - 1; i >= 0; i-- {
		if fits(i) {
			return true
		}
	}
	return false
}

// movePage gives class `to` one page taken from the class whose least
// recently used item is the oldest, if that item is older than `to`'s own
// oldest (otherwise `to` should simply evict its own tail). The victim
// evicts from its LRU tail until a whole page of its chunks is free.
// Real memcached moves the physical page and evicts exactly the items on
// it; chunks within a class are interchangeable here, which keeps the
// accounting identical and the code short.
func (t *slabTable) movePage(to int) bool {
	own := uint64(1<<64 - 1)
	if back := t.classes[to].lru.Back(); back != nil {
		own = back.Value.(*slabItem).seen
	}
	victim, oldest := -1, own
	for i, c := range t.classes {
		if i == to || c.pages == 0 {
			continue
		}
		if c.free() >= c.perPage { // a whole empty page: take it for free
			victim, oldest = i, 0
			break
		}
		if back := c.lru.Back(); back != nil && back.Value.(*slabItem).seen < oldest {
			victim, oldest = i, back.Value.(*slabItem).seen
		}
	}
	if victim < 0 {
		return false
	}
	v := t.classes[victim]
	for v.free() < v.perPage {
		t.unlink(v.lru.Back())
		t.moveEvicts++
	}
	v.pages--
	t.classes[to].pages++
	t.pageMoves++
	return true
}

// memStats fills the memory fields of StoreStats.
func (t *slabTable) memStats(s *StoreStats) {
	s.MaxBytes = t.cfg.MaxBytes
	s.ItemBytes = t.itemBytes
	s.PageMoves = t.pageMoves
	s.Rejected += t.rejected
	for _, c := range t.classes {
		s.ChunkBytes += c.used * c.chunk
		s.PagesAssigned += c.pages
	}
	s.Evictions += t.moveEvicts
}

func (t *slabTable) classStats() []SlabClassStats {
	out := []SlabClassStats{}
	for _, c := range t.classes {
		if c.pages == 0 {
			continue
		}
		out = append(out, SlabClassStats{ChunkBytes: c.chunk, Pages: c.pages, UsedChunks: c.used, Items: c.lru.Len(), Evictions: c.evictions})
	}
	return out
}
