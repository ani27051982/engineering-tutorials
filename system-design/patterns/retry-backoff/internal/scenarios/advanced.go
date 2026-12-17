// Scenarios for the "Going deeper" part: partitioned retry budgets with a
// hot key and rebalancing, and what retries do to consistency.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"errors"
	"fmt"
	"math/rand/v2"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
)

// ---------------------------------------------------------------------------
// Partitioned budgets
// ---------------------------------------------------------------------------

// PartitionRow is one budget configuration.
type PartitionRow struct {
	Name               string  `json:"name"`
	DeadShard          string  `json:"dead_shard"`
	DeadShardTraffic   float64 `json:"dead_shard_traffic_pct"`
	HealthySuccessPct  float64 `json:"healthy_shard_success_pct"`
	OverallSuccessPct  float64 `json:"overall_success_pct"`
	RetriesOnDead      int     `json:"retries_spent_on_dead_shard"`
	RetriesOnHealthy   int     `json:"retries_on_healthy_shards"`
	DeniedOnHealthy    int     `json:"retries_denied_on_healthy_shards"`
	AttemptsPerRequest float64 `json:"attempts_per_request"`
}

const (
	partKeys     = 2000
	partRequests = 20000
	partVnodes   = 64
)

func shardNames(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("s%d", i+1)
	}
	return out
}

// zipfKeys draws the key of every request: key-0 is the hottest.
func zipfKeys() []string {
	z := rand.NewZipf(retry.NewRand(3), 1.1, 1, partKeys-1)
	keys := make([]string, partRequests)
	for i := range keys {
		keys[i] = fmt.Sprintf("key-%d", z.Uint64())
	}
	return keys
}

// runPartition sends the requests through the ring. One shard is down; the
// others fail 3% of attempts at random. Up to 3 attempts per request,
// retries paid from one shared budget or from a budget per shard.
func runPartition(name string, ring *retry.Ring, keys []string, dead string, perShard bool) PartitionRow {
	newBudget := func() *retry.Budget { return retry.NewBudget(0.1, 10, 0) }
	shared := &retry.Policy{MaxAttempts: 3, Budget: newBudget()}
	policies := map[string]*retry.Policy{}
	policyFor := func(shard string) *retry.Policy {
		if !perShard {
			return shared
		}
		p, ok := policies[shard]
		if !ok {
			p = &retry.Policy{MaxAttempts: 3, Budget: newBudget()}
			policies[shard] = p
		}
		return p
	}
	rng := retry.NewRand(8)
	row := PartitionRow{Name: name, DeadShard: dead}
	var deadReqs, healthyReqs, healthyOK, ok, attempts int
	fail := retry.Verdict{Retry: true, Reason: "status_503"}
	for i, key := range keys {
		now := epoch.Add(time.Duration(i) * time.Millisecond)
		shard := ring.Owner(key)
		p := policyFor(shard)
		p.Budget.Deposit()
		isDead := shard == dead
		if isDead {
			deadReqs++
		} else {
			healthyReqs++
		}
		for attempt := 1; ; attempt++ {
			attempts++
			if !isDead && rng.Int64N(100) >= 3 {
				ok++
				if !isDead {
					healthyOK++
				}
				break
			}
			d := p.Next(attempt, fail, 0, now, time.Time{})
			if !d.Retry {
				if d.Reason == retry.StopBudget && !isDead {
					row.DeniedOnHealthy++
				}
				break
			}
			if isDead {
				row.RetriesOnDead++
			} else {
				row.RetriesOnHealthy++
			}
		}
	}
	row.DeadShardTraffic = r2(100 * float64(deadReqs) / float64(len(keys)))
	if healthyReqs > 0 {
		row.HealthySuccessPct = r2(100 * float64(healthyOK) / float64(healthyReqs))
	}
	row.OverallSuccessPct = r2(100 * float64(ok) / float64(len(keys)))
	row.AttemptsPerRequest = r2(float64(attempts) / float64(len(keys)))
	return row
}

// PartitionedBudgets compares one shared budget with a budget per shard,
// with the dead shard cold or holding the hottest key, then rebalances by
// taking the dead shard out of the ring. It also measures how many keys
// move when the ring changes.
func PartitionedBudgets() map[string]any {
	keys := zipfKeys()
	ring := retry.NewRing(partVnodes, shardNames(4)...)
	hot := ring.Owner("key-0")
	cold := ""
	for _, s := range ring.Shards() {
		if s != hot {
			cold = s
			break
		}
	}
	traffic := map[string]int{}
	hotKey := 0
	for _, k := range keys {
		traffic[ring.Owner(k)]++
		if k == "key-0" {
			hotKey++
		}
	}
	trafficPct := map[string]float64{}
	for s, n := range traffic {
		trafficPct[s] = r2(100 * float64(n) / float64(len(keys)))
	}
	rows := []PartitionRow{
		runPartition("one shared budget, dead shard is cold", ring, keys, cold, false),
		runPartition("budget per shard, dead shard is cold", ring, keys, cold, true),
		runPartition("one shared budget, dead shard holds the hot key", ring, keys, hot, false),
		runPartition("budget per shard, dead shard holds the hot key", ring, keys, hot, true),
	}
	// Rebalance: take the dead hot shard out of the ring.
	moved := movedKeys(ring, func(r *retry.Ring) { r.Remove(hot) })
	rebalanced := retry.NewRing(partVnodes, shardNames(4)...)
	rebalanced.Remove(hot)
	rows = append(rows, runPartition("dead shard taken out of the ring, budget per shard", rebalanced, keys, hot, true))
	added := movedKeys(ring, func(r *retry.Ring) { r.Add("s5") })
	return map[string]any{
		"shards": 4, "keys": partKeys, "requests": partRequests, "vnodes": partVnodes,
		"hot_key_share_pct": r2(100 * float64(hotKey) / float64(len(keys))), "hot_shard": hot, "cold_dead_shard": cold,
		"traffic_pct":               trafficPct,
		"rows":                      rows,
		"keys_moved_removing_shard": moved,
		"keys_moved_adding_5th":     added,
	}
}

// movedKeys counts the keys whose owner changes when change is applied to
// a copy of the ring.
func movedKeys(ring *retry.Ring, change func(*retry.Ring)) int {
	after := retry.NewRing(partVnodes, ring.Shards()...)
	change(after)
	n := 0
	for i := 0; i < partKeys; i++ {
		k := fmt.Sprintf("key-%d", i)
		if ring.Owner(k) != after.Owner(k) {
			n++
		}
	}
	return n
}

// ---------------------------------------------------------------------------
// Consistency: at-least-once, idempotency keys, conditional writes
// ---------------------------------------------------------------------------

// OrderRow is one client strategy against a server that loses the first
// reply after committing the order.
type OrderRow struct {
	Name          string `json:"name"`
	Attempts      int    `json:"attempts"`
	OrdersCreated int64  `json:"orders_created"`
	ClientSaw     string `json:"client_saw"`
}

// Consistency shows the duplicate a retried POST creates, the fix with an
// Idempotency-Key, and the lost update a delayed retry of an idempotent PUT
// causes without a version check.
func Consistency() map[string]any {
	orderRows := []OrderRow{
		placeOrder("naive client: retries any 503, no key", true, ""),
		placeOrder("this policy: POST without a key is not retried", false, ""),
		placeOrder("this policy: POST with Idempotency-Key", false, "order-42"),
	}
	store := retry.NewIdempotencyStore()
	_, _, _ = store.Do("k1", []byte(`{"item":"book"}`), func() retry.StoredResponse { return retry.StoredResponse{Status: 201} })
	_, _, reuseErr := store.Do("k1", []byte(`{"item":"car"}`), func() retry.StoredResponse { return retry.StoredResponse{Status: 201} })

	return map[string]any{
		"orders":                   orderRows,
		"key_reused_with_new_body": errString(reuseErr),
		"lost_update": map[string]any{
			"unconditional_put": lostUpdate(false),
			"put_with_if_match": lostUpdate(true),
		},
	}
}

func errString(err error) string {
	if err == nil {
		return ""
	}
	return err.Error()
}

// placeOrder runs one client against a server whose first reply is lost
// after the order is committed (it answers 503 although the work is done).
func placeOrder(name string, naive bool, key string) OrderRow {
	var orders int64
	store := retry.NewIdempotencyStore()
	calls := 0
	server := func() retry.Attempt {
		calls++
		work := func() retry.StoredResponse {
			orders++
			return retry.StoredResponse{Status: 201, Body: fmt.Sprintf(`{"order_id":%d}`, orders)}
		}
		var resp retry.StoredResponse
		if key != "" {
			resp, _, _ = store.Do(key, []byte(`{"item":"book"}`), work)
		} else {
			resp = work()
		}
		if calls == 1 {
			return retry.Attempt{Status: 503} // committed, but the reply is lost
		}
		return retry.Attempt{Status: resp.Status}
	}
	p := &retry.Policy{MaxAttempts: 3, Sleep: retry.NoSleep}
	idempotent := retry.Idempotent("POST", key) || naive
	res := p.Do(context.Background(), idempotent, func(context.Context, int) retry.Attempt { return server() })
	saw := fmt.Sprintf("%d after %d attempt(s)", res.Last.Status, res.Attempts)
	if res.StopReason != retry.StopOK {
		saw += ", outcome unknown to the client"
	}
	return OrderRow{Name: name, Attempts: res.Attempts, OrdersCreated: orders, ClientSaw: saw}
}

// lostUpdate: A writes x = "A" (its reply is lost), B then writes x = "B",
// then A's retry of the same PUT arrives late.
func lostUpdate(conditional bool) map[string]any {
	s := retry.NewVersionedStore()
	s.Put("x", "initial")
	_, vA := s.Get("x")
	steps := []string{}
	put := func(who, value string, expected int64) {
		if !conditional {
			v := s.Put("x", value)
			steps = append(steps, fmt.Sprintf("%s: PUT x=%s -> version %d", who, value, v))
			return
		}
		v, err := s.PutIf("x", value, expected)
		if errors.Is(err, retry.ErrVersionMismatch) {
			steps = append(steps, fmt.Sprintf("%s: PUT x=%s If-Match %d -> 412 (now version %d)", who, value, expected, v))
			return
		}
		steps = append(steps, fmt.Sprintf("%s: PUT x=%s If-Match %d -> version %d", who, value, expected, v))
	}
	put("A", "A", vA) // applied, reply lost
	_, vB := s.Get("x")
	put("B", "B", vB)
	put("A retry", "A", vA) // the delayed retry
	final, version := s.Get("x")
	return map[string]any{"steps": steps, "final_value": final, "final_version": version, "b_write_lost": final != "B"}
}
