// Tests of the map and of a router's copy of it.
//
// Author: Animesh Kumar Dubey

package cells

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func goodMap(version uint64) Map {
	return Map{Generation: 3, Version: version, Cells: map[string][]string{"cell-1": {"http://a"}, "cell-2": {"http://b"}},
		Customers: map[string]Entry{"acme": {"cell-1", 1}, "globex": {"cell-2", 4}}}
}

// What a router must never start to believe.
func TestBadMapsAreRefused(t *testing.T) {
	ring, other := randomKeys("map"), randomKeys("map")
	change := func(f func(m *Map)) []byte {
		m := goodMap(6)
		f(&m)
		return sealMap(ring, m)
	}
	good := sealMap(ring, goodMap(6))
	bad := map[string][]byte{
		"nothing at all":        {},
		"half a file":           good[:len(good)-9],
		"one changed letter":    []byte(strings.Replace(string(good), "acme", "acmf", 1)),
		"another key":           sealMap(other, goodMap(6)),
		"no JSON":               []byte(ring.Sign(hexSum([]byte("[1]"))) + "\n[1]"),
		"the same version":      change(func(m *Map) { m.Version = 5 }),
		"an older version":      change(func(m *Map) { m.Version = 4 }),
		"an older store":        change(func(m *Map) { m.Generation, m.Version = 2, 99 }),
		"no customers":          change(func(m *Map) { m.Customers = nil }),
		"no cells":              change(func(m *Map) { m.Cells = nil }),
		"an unknown cell":       change(func(m *Map) { m.Customers["acme"] = Entry{"cell-9", 1} }),
		"a cell without server": change(func(m *Map) { m.Cells["cell-1"] = nil }),
		"no epoch":              change(func(m *Map) { m.Customers["acme"] = Entry{"cell-1", 0} }),
	}
	for name, text := range bad {
		path := filepath.Join(t.TempDir(), "r.map")
		c := NewMapCache(ring, path)
		if err := c.Offer(sealMap(ring, goodMap(5))); err != nil {
			t.Fatal(err)
		}
		if err := c.Offer(text); err == nil {
			t.Errorf("%s: accepted", name)
		}
		if s := c.Status(); s.Version != 5 || s.Refused != 1 || s.Last == "" {
			t.Errorf("%s: %+v", name, s)
		}
		// The good copy is still on disk.
		if s := NewMapCache(ring, path).Status(); s.Version != 5 || s.Source != "disk" || s.Customers != 2 || s.Cells != 2 {
			t.Errorf("%s: after a restart: %+v", name, s)
		}
	}
}

func TestDamagedCopyOnDiskIsNotUsed(t *testing.T) {
	ring, path := randomKeys("map"), filepath.Join(t.TempDir(), "r.map")
	if err := os.WriteFile(path, sealMap(ring, goodMap(5))[:80], 0o600); err != nil {
		t.Fatal(err)
	}
	c := NewMapCache(ring, path)
	if _, _, err := c.Lookup("acme"); err != ErrNoMap {
		t.Errorf("%v", err)
	}
	if err := c.Offer(sealMap(ring, goodMap(1))); err != nil {
		t.Errorf("a good map after a damaged copy: %v", err)
	}
}

// A store that starts from nothing counts its versions from 1 again. Its maps
// are newer all the same, and what cells said about the old ones is over.
func TestMapOfALaterStoreIsNewer(t *testing.T) {
	ring := randomKeys("map")
	c := NewMapCache(ring, "")
	if err := c.Offer(sealMap(ring, goodMap(50))); err != nil {
		t.Fatal(err)
	}
	c.Learn("acme", Entry{"cell-2", 7})
	m := goodMap(1)
	m.Generation = 4
	if err := c.Offer(sealMap(ring, m)); err != nil {
		t.Fatal(err)
	}
	if e, _, err := c.Lookup("acme"); err != nil || e != (Entry{"cell-1", 1}) {
		t.Errorf("%+v %v", e, err)
	}
	if s := c.Status(); s.Generation != 4 || s.Version != 1 {
		t.Errorf("%+v", s)
	}
}

func TestCopyThatCannotBeWritten(t *testing.T) {
	ring := randomKeys("map")
	c := NewMapCache(ring, "/nowhere/r.map")
	if err := c.Offer(sealMap(ring, goodMap(5))); err == nil {
		t.Error("no error, and no copy")
	}
	if _, _, err := c.Lookup("acme"); err != nil {
		t.Errorf("the map in memory must work all the same: %v", err)
	}
	c.path = filepath.Join(t.TempDir(), "r.map") // the disk works again
	if err := c.save(); err != nil || NewMapCache(ring, c.path).Status().Version != 5 {
		t.Errorf("the next try: %v", err)
	}
	dir := t.TempDir()
	if err := replaceFile(dir, []byte("x")); err == nil {
		t.Error("replaced a folder")
	}
	if left, _ := filepath.Glob(filepath.Join(filepath.Dir(dir), ".map-*")); len(left) != 0 {
		t.Errorf("left over: %v", left)
	}
}

func TestLookupAndLearn(t *testing.T) {
	ring := randomKeys("map")
	c := NewMapCache(ring, "")
	if c.Learn("acme", Entry{"cell-2", 2}) {
		t.Error("learned something without a map")
	}
	if err := c.Offer(sealMap(ring, goodMap(5))); err != nil {
		t.Fatal(err)
	}
	at := func(customer string) Entry {
		e, urls, err := c.Lookup(customer)
		if err != nil || len(urls) != 1 {
			t.Fatalf("%s: %v %v", customer, urls, err)
		}
		return e
	}
	if _, _, err := c.Lookup("nobody"); err != ErrNoCustomer {
		t.Errorf("%v", err)
	}
	for _, bad := range []Entry{{"cell-9", 9}, {"cell-2", 1}, {"cell-2", 0}} {
		if c.Learn("acme", bad) {
			t.Errorf("learned %+v", bad)
		}
	}
	if !c.Learn("acme", Entry{"cell-2", 2}) || at("acme") != (Entry{"cell-2", 2}) {
		t.Errorf("%+v", at("acme"))
	}
	if !c.Learn("acme", Entry{"", 3}) || at("acme") != (Entry{"cell-2", 3}) {
		t.Errorf("the same cell at a new epoch: %+v", at("acme"))
	}
	// A newer map that is still behind for this customer does not take the
	// router back; one that has caught up ends the hint.
	if err := c.Offer(sealMap(ring, goodMap(6))); err != nil {
		t.Fatal(err)
	}
	if at("acme").Epoch != 3 {
		t.Errorf("went back: %+v", at("acme"))
	}
	m := goodMap(7)
	m.Customers["acme"] = Entry{"cell-1", 4}
	if err := c.Offer(sealMap(ring, m)); err != nil {
		t.Fatal(err)
	}
	if at("acme") != (Entry{"cell-1", 4}) || len(c.hints) != 0 {
		t.Errorf("%+v, %d hints", at("acme"), len(c.hints))
	}
}
