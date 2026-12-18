// Unit tests of the three due indexes: they must agree on what is due,
// and the bucket and heap indexes must look at far fewer entries than a
// scan of every job.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"fmt"
	"testing"
	"time"
)

func TestDueIndexesAgree(t *testing.T) {
	idx := []DueIndex{NewScanIndex(), NewHeapIndex(), NewBucketIndex(time.Minute)}
	for i := 0; i < 5000; i++ {
		due := Epoch.Add(time.Duration(hash64(fmt.Sprint(i))%7200) * time.Second)
		for _, x := range idx {
			x.Set(fmt.Sprintf("job-%05d", i), due)
		}
	}
	for i := 0; i < 5000; i += 7 {
		for _, x := range idx {
			x.Remove(fmt.Sprintf("job-%05d", i))
		}
	}
	for _, x := range idx {
		x.Set("job-00001", Epoch.Add(-time.Hour)) // moved earlier
	}
	for now := Epoch; now.Before(Epoch.Add(2 * time.Hour)); now = now.Add(37 * time.Second) {
		var want []DueEntry
		for k, x := range idx {
			got := x.Due(now, 0)
			if k == 0 {
				want = got
				continue
			}
			if len(got) != len(want) {
				t.Fatalf("%T at %v: %d due, scan says %d", x, now, len(got), len(want))
			}
			for i := range got {
				if got[i] != want[i] {
					t.Fatalf("%T at %v: entry %d is %+v, scan says %+v", x, now, i, got[i], want[i])
				}
			}
		}
		// fire what is due: move each to an hour later
		for _, e := range want {
			for _, x := range idx {
				x.Set(e.JobID, e.Due.Add(3*time.Hour))
			}
		}
	}
	if idx[0].Len() != idx[1].Len() || idx[1].Len() != idx[2].Len() {
		t.Fatalf("lengths %d %d %d", idx[0].Len(), idx[1].Len(), idx[2].Len())
	}
}

func TestDueIndexLimitAndCost(t *testing.T) {
	scan, bucket := NewScanIndex(), NewBucketIndex(time.Minute)
	for i := 0; i < 10000; i++ {
		due := Epoch.Add(time.Duration(i) * time.Second) // one job per second over ~2.8 hours
		scan.Set(fmt.Sprint(i), due)
		bucket.Set(fmt.Sprint(i), due)
	}
	now := Epoch.Add(30 * time.Second)
	if got := bucket.Due(now, 10); len(got) != 10 || !got[0].Due.Equal(Epoch) {
		t.Fatalf("limit: %d entries, first %v", len(got), got)
	}
	scan.Due(now, 0)
	bucket.Due(now, 0)
	if scan.Examined() < 10000 || bucket.Examined() > 200 {
		t.Fatalf("examined: scan %d, bucket %d", scan.Examined(), bucket.Examined())
	}
}
