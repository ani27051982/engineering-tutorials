// Unit tests for the load-test simulation: it is deterministic, and on a
// small web it keeps the rules the README's table claims.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"reflect"
	"testing"
	"time"

	crawler "tutorials/system-design/web-crawler"
)

func small() Workload {
	w := DefaultWorkload()
	w.Hosts, w.TotalPages, w.Duration = 60, 3000, 2*time.Minute
	w.JoinAt, w.CrashAt = 40*time.Second, 80*time.Second
	return w
}

func TestSimulationIsDeterministic(t *testing.T) {
	cfg := Config{Name: "4 nodes", Nodes: 4, Partition: crawler.PartitionByHost, Churn: true}
	a, b := Run(small(), cfg), Run(small(), cfg)
	if !reflect.DeepEqual(a, b) {
		t.Fatalf("two runs differ:\n%+v\n%+v", a, b)
	}
}

func TestSmallWebKeepsTheRulesByHostAndBreaksThemByURL(t *testing.T) {
	byHost := Run(small(), Config{Name: "host", Nodes: 4, Partition: crawler.PartitionByHost, Churn: true})
	if byHost.Requests == 0 || byHost.DuplicateFetches != 0 || byHost.LostURLs != 0 || byHost.PolitenessViolations != 0 {
		t.Fatalf("by host: %+v", byHost)
	}
	byURL := Run(small(), Config{Name: "url", Nodes: 4, Partition: crawler.PartitionByURL})
	if byURL.PolitenessViolations == 0 {
		t.Fatal("URL partitioning should break the crawl delay")
	}
}

// A page whose first request died with its node once counted as fetched: the
// next request could get a 304 for a page nobody had, and it was counted as
// a revisit.
func TestPageLostWithItsNodeIsStillNew(t *testing.T) {
	w := small()
	w.MedianLatency = 2 * time.Second // so the crash catches first fetches in flight
	rn := newRunner(w, Config{Name: "4 nodes", Nodes: 4, Partition: crawler.PartitionByHost, Churn: true})
	rn.loop()
	stored := 0
	for _, p := range rn.pages {
		if p.committed > 0 {
			stored++
		}
	}
	if rn.c.Stats().Requeued == 0 {
		t.Fatal("the crash should catch a fetch in flight")
	}
	if rn.res.NewPages != stored {
		t.Fatalf("%d new pages counted, %d pages stored", rn.res.NewPages, stored)
	}
}
