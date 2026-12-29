// Tests for writes and watches.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"testing"
	"time"
)

func TestWriteServer(t *testing.T) {
	c, _ := lab(t, ClusterConfig{})
	w := c.Writer
	first, err := w.Write(ctx0, WriteRequest{Add: []Tuple{MustTuple(bobSees)}})
	if err != nil {
		t.Fatal(err)
	}
	x := obj(t, "doc:x")
	ok := WriteRequest{Remove: []Tuple{MustTuple(bobSees)}, If: WriteConditions{Exists: []Tuple{MustTuple(bobSees)}, Absent: []Tuple{MustTuple(aliceOwn)},
		Unchanged: []Unchanged{{x, first.Token}}}}
	if _, err := w.Write(ctx0, ok); err != nil {
		t.Fatal(err)
	}
	_, err = w.Write(ctx0, ok)
	wantErr(t, err, ErrConflict) // the tuple is gone, and the object has changed
	_, err = w.Write(ctx0, WriteRequest{})
	wantErr(t, err, ErrBadRequest)
	_, err = w.Write(ctx0, WriteRequest{Add: ok.Remove, If: WriteConditions{Unchanged: []Unchanged{{x, "forged"}}}})
	wantErr(t, err, ErrBadToken)
	if got := ok.types(); len(got) != 4 || got[3] != "doc" {
		t.Errorf("%v", got)
	}
}

func TestWatchHasNoGaps(t *testing.T) {
	c, clock := lab(t, ClusterConfig{})
	w := c.Writer
	start, err := w.Watch(ctx0, WatchRequest{Types: []string{"doc"}})
	if err != nil || len(start.Events) != 0 {
		t.Fatalf("%+v %v", start, err)
	}
	mustWrite(t, c.Main, adds(bobSees))
	mustWrite(t, c.Main, adds("group:g#member@user:bob"))
	mustWrite(t, c.Main, append(removes(bobSees), adds("folder:f#owner@user:bob")...))
	var got []string
	token := start.Token
	for i := 0; i < 3; i++ {
		r, err := w.Watch(ctx0, WatchRequest{Token: token, Types: []string{"doc"}, Limit: 1})
		if err != nil {
			t.Fatal(err)
		}
		for _, e := range r.Events {
			for _, x := range e.Changes {
				got = append(got, x.Tuple.String())
			}
		}
		token = r.Token
	}
	if len(got) != 2 || got[0] != bobSees || got[1] != bobSees {
		t.Errorf("%v", got)
	}
	before := clock.Now()
	if r, err := w.Watch(ctx0, WatchRequest{Token: token, WaitMs: 100}); err != nil || len(r.Events) != 0 || clock.Now().Sub(before) != 100*time.Millisecond {
		t.Errorf("%+v %v after %v", r, err, clock.Now().Sub(before))
	}
	c.Main.TrimLog(3)
	_, err = w.Watch(ctx0, WatchRequest{Token: start.Token})
	wantErr(t, err, ErrLogGone)
	_, err = w.Watch(ctx0, WatchRequest{Token: "forged"})
	wantErr(t, err, ErrBadToken)
	c.Main.SetFault(FaultDown)
	_, err = w.Watch(ctx0, WatchRequest{})
	wantErr(t, err, ErrStoreDown)
}

func TestWatchesEndWhenTheServerStops(t *testing.T) {
	c, clock := lab(t, ClusterConfig{})
	c.Writer.EndWatches()
	r, err := c.Writer.Watch(ctx0, WatchRequest{WaitMs: 10000})
	if err != nil || r.Token == "" || clock.Now() != Epoch {
		t.Errorf("%+v %v after %v", r, err, clock.Now().Sub(Epoch))
	}
}
