// The judge must find what is wrong, or its silence means nothing.
//
// Author: Animesh Kumar Dubey

package ledger

import (
	"testing"

	cells "tutorials/system-design/scalability/cell-based-architecture"
)

var call = cells.Call{Customer: "acme", Epoch: 1}

func order(t *testing.T, l *Ledger, db *cells.DB, key, item string) {
	t.Helper()
	o, _, err := db.Create(call, key, item, 1)
	if err != nil {
		t.Fatal(err)
	}
	l.Acked("acme", item, o.ID)
}

func TestVerdicts(t *testing.T) {
	for name, x := range map[string]struct {
		spoil func(l *Ledger, a, b *cells.DB)
		want  Verdict
	}{
		"all is well":                  {func(*Ledger, *cells.DB, *cells.DB) {}, Verdict{Acked: 2}},
		"lost":                         {func(l *Ledger, _, _ *cells.DB) { l.Acked("acme", "gone", "acme-9") }, Verdict{Acked: 3, Lost: 1}},
		"another order has the number": {func(l *Ledger, _, _ *cells.DB) { l.Acked("acme", "gone", "acme-1") }, Verdict{Acked: 3, Lost: 1}},
		"two orders for one key":       {func(l *Ledger, a, _ *cells.DB) { _, _, _ = a.Create(call, "", "k1", 1); a.Confirm(9) }, Verdict{Acked: 2, Doubled: 1}},
		"two answers for one key":      {func(l *Ledger, _, _ *cells.DB) { l.Acked("acme", "k1", "acme-7") }, Verdict{Acked: 2, Doubled: 1}},
		"never confirmed":              {func(l *Ledger, a, _ *cells.DB) { _, _, _ = a.Create(call, "k3", "k3", 1) }, Verdict{Acked: 2, Unconfirmed: 1}},
		"two owners, and both work": {func(l *Ledger, _, b *cells.DB) {
			_ = b.OpenNew("acme")
			_, _, _ = b.Create(call, "k1", "k1", 1)
			b.Confirm(9)
		}, Verdict{Acked: 2, Reconfirmed: 1, TwoOwners: 1}},
	} {
		l, a, b := New(), cells.NewDB(), cells.NewDB()
		l.Watch("a", a)
		l.Watch("b", b)
		if err := a.OpenNew("acme"); err != nil {
			t.Fatal(err)
		}
		order(t, l, a, "k1", "k1")
		order(t, l, a, "k2", "k2")
		a.Confirm(9)
		x.spoil(l, a, b)
		got := l.Check(func(string) *cells.DB { return a })
		notes := len(got.Notes)
		got.Notes = nil
		if got.OK() != (name == "all is well") || got.Acked != x.want.Acked || got.Lost != x.want.Lost || got.Doubled != x.want.Doubled ||
			got.Unconfirmed != x.want.Unconfirmed || got.Reconfirmed != x.want.Reconfirmed || got.TwoOwners != x.want.TwoOwners {
			t.Errorf("%s: %+v, want %+v", name, got, x.want)
		}
		if (notes > 0) != (x.want.Doubled+x.want.TwoOwners > 0) {
			t.Errorf("%s: %d notes", name, notes)
		}
	}
	// Nobody serves the customer: everything is lost.
	l := New()
	l.Acked("acme", "k", "acme-1")
	if v := l.Check(func(string) *cells.DB { return cells.NewDB() }); v.Lost != 1 {
		t.Errorf("%+v", v)
	}
}
