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
