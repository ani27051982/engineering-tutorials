// Partitioning documents across document servers: 2,000 documents with a
// Zipf-shaped load plus one viral document, placed by rendezvous hashing
// on 4, 8 and 16 nodes, then rebalanced by moving the neighbours of hot
// documents (Placement.Rebalance, the real code). It also counts how many
// documents move when one node dies, rendezvous hashing against the naive
// hash(doc) mod N.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"hash/fnv"
	"math"
	"math/rand"

	collab "tutorials/system-design/full-systems/collaborative-editing"
)

// PlacementWorkload is the document population.
type PlacementWorkload struct {
	Docs          int     `json:"docs"`
	ZipfS         float64 `json:"zipf_s"`
	BackgroundOps float64 `json:"background_ops_per_s"`
	ViralOps      float64 `json:"viral_doc_ops_per_s"`
	NodeCapacity  float64 `json:"node_capacity_ops_per_s"`
	HotShare      float64 `json:"hot_document_share_of_capacity"` // this much of a node or more: never moved
	Slack         float64 `json:"rebalance_slack"`
	Seed          int64   `json:"seed"`
}

// DefaultPlacementWorkload is the README's partitioning example.
func DefaultPlacementWorkload() PlacementWorkload {
	return PlacementWorkload{Docs: 2000, ZipfS: 0.8, BackgroundOps: 6000, ViralOps: 500, NodeCapacity: 1500, HotShare: 0.25, Slack: 0.15, Seed: 7}
}

// PlacementRow is one cluster size.
type PlacementRow struct {
	Nodes              int     `json:"nodes"`
	AvgLoad            float64 `json:"avg_load"`
	MaxBefore          float64 `json:"max_load_before"`
	MaxOverAvgBefore   float64 `json:"max_over_avg_before"`
	OverCapBefore      int     `json:"nodes_over_capacity_before"`
	Moves              int     `json:"docs_moved"`
	MovedLoadPct       float64 `json:"load_moved_pct"`
	MaxAfter           float64 `json:"max_load_after"`
	MaxOverAvgAfter    float64 `json:"max_over_avg_after"`
	OverCapAfter       int     `json:"nodes_over_capacity_after"`
	ViralNodeLoad      float64 `json:"viral_node_load_after"`
	ViralNodeDocs      int     `json:"viral_node_docs_after"`
	ViralMoved         bool    `json:"viral_doc_moved"`
	MovedOnCrashHRWPct float64 `json:"docs_moved_on_node_loss_rendezvous_pct"`
	MovedOnCrashModPct float64 `json:"docs_moved_on_node_loss_mod_n_pct"`
}

// DocLoads builds the per-document load (ops/s).
func DocLoads(w PlacementWorkload) map[string]float64 {
	rng := rand.New(rand.NewSource(w.Seed))
	weights := make([]float64, w.Docs)
	sum := 0.0
	for i := range weights {
		weights[i] = 1 / math.Pow(float64(i+1), w.ZipfS)
		sum += weights[i]
	}
	rng.Shuffle(len(weights), func(i, j int) { weights[i], weights[j] = weights[j], weights[i] })
	load := map[string]float64{"viral": w.ViralOps}
	for i, x := range weights {
		load[fmt.Sprintf("doc-%04d", i)] = math.Round(w.BackgroundOps*x/sum*100) / 100
	}
	return load
}

func modOwner(doc string, n int) int {
	h := fnv.New64a()
	h.Write([]byte(doc))
	return int(h.Sum64() % uint64(n))
}

// RunPlacement runs one cluster size.
func RunPlacement(w PlacementWorkload, nodes int) PlacementRow {
	load := DocLoads(w)
	var ids []string
	for i := 1; i <= nodes; i++ {
		ids = append(ids, fmt.Sprintf("n%d", i))
	}
	p := collab.NewPlacement(ids...)
	p.HotLoad = w.HotShare * w.NodeCapacity
	viralOn := p.Owner("viral")
	row := PlacementRow{Nodes: nodes}
	total := 0.0
	for _, l := range load {
		total += l
	}
	row.AvgLoad = round2(total / float64(nodes))
	stats := func() (mx float64, over int) {
		for _, l := range p.NodeLoads(load) {
			mx = math.Max(mx, l)
			if l > w.NodeCapacity {
				over++
			}
		}
		return
	}
	mx, over := stats()
	row.MaxBefore, row.MaxOverAvgBefore, row.OverCapBefore = round2(mx), round2(mx/(total/float64(nodes))), over
	moves := p.Rebalance(load, w.Slack, 500)
	row.Moves = len(moves)
	moved := 0.0
	for _, m := range moves {
		moved += m.Load
	}
	row.MovedLoadPct = round2(100 * moved / total)
	mx, over = stats()
	row.MaxAfter, row.MaxOverAvgAfter, row.OverCapAfter = round2(mx), round2(mx/(total/float64(nodes))), over
	vn := p.Owner("viral")
	row.ViralMoved = vn != viralOn
	row.ViralNodeLoad = round2(p.NodeLoads(load)[vn])
	for d := range load {
		if p.Owner(d) == vn {
			row.ViralNodeDocs++
		}
	}
	// Lose the last node: who moves? (fresh placement, no pins)
	fresh := collab.NewPlacement(ids...)
	before := map[string]string{}
	for d := range load {
		before[d] = fresh.Owner(d)
	}
	fresh.SetDown(ids[len(ids)-1], true)
	movedHRW, movedMod := 0, 0
	for d := range load {
		if fresh.Owner(d) != before[d] {
			movedHRW++
		}
		if modOwner(d, nodes) != modOwner(d, nodes-1) {
			movedMod++
		}
	}
	row.MovedOnCrashHRWPct = round2(100 * float64(movedHRW) / float64(len(load)))
	row.MovedOnCrashModPct = round2(100 * float64(movedMod) / float64(len(load)))
	return row
}

// RunPlacementAll runs 4, 8 and 16 nodes.
func RunPlacementAll(w PlacementWorkload) []PlacementRow {
	var out []PlacementRow
	for _, n := range []int{4, 8, 16} {
		out = append(out, RunPlacement(w, n))
	}
	return out
}
