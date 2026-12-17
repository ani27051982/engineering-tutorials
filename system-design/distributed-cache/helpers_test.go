// Unit tests for the distributed-cache package: helpers.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"fmt"
	"testing"
	"time"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// cluster builds in-process nodes a, b, c on one fake clock.
func cluster(capacity int) (*FakeClock, map[string]*Node) {
	clk := NewFakeClock(t0)
	nodes := map[string]*Node{}
	for _, n := range []string{"a", "b", "c"} {
		nodes[n] = NewNode(n, capacity, clk)
	}
	return clk, nodes
}

func client(t *testing.T, clk Clock, nodes map[string]*Node, near *NearConfig, versions *Counter) *Client {
	t.Helper()
	apis := map[string]NodeAPI{}
	for n, node := range nodes {
		apis[n] = node
	}
	c, err := NewClient(Config{Nodes: apis, Replication: 2, Versions: versions, Clock: clk, Near: near})
	if err != nil {
		t.Fatal(err)
	}
	return c
}

func key(i int) string { return fmt.Sprintf("key-%d", i) }
