// The lesson's metrics, all in one place so the server, the nodes and the
// tests agree on names. Every method is safe on a nil *Metrics, so the
// simulation and unit tests can run the same code without a registry.
//
// Author: Animesh Kumar Dubey
package collab

// Metrics are the counters, gauges and histograms behind GET /metrics.
type Metrics struct {
	Reg        *Registry
	Requests   *CounterVec // route, code
	Ops        *CounterVec // outcome (a fixed set, see Node.submit)
	OpLatency  *Histogram  // submit handling time, log write included
	Transforms *CounterVec // where: server
	Presence   *CounterVec // outcome: broadcast, coalesced
	Failovers  *CounterVec // doc owner changes after a crash
	Snapshots  *CounterVec
	Compacted  *CounterVec // log entries dropped by compaction
	CRDTOps    *CounterVec
	Lost       *CounterVec // acknowledged ops that were never logged (ack-before-log only)
}

// NewMetrics registers every metric on a new registry. gauges, if not nil,
// registers live gauges (read at scrape time).
func NewMetrics() *Metrics {
	r := NewRegistry()
	return &Metrics{
		Reg:        r,
		Requests:   r.NewCounterVec("collab_requests_total", "HTTP requests by route and status code.", "route", "code"),
		Ops:        r.NewCounterVec("collab_ops_total", "Submitted OT operations by outcome.", "outcome"),
		OpLatency:  r.NewHistogram("collab_op_seconds", "Time to accept one operation on the owner (transform, log write, commit).", []float64{0.0001, 0.00025, 0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 1}),
		Transforms: r.NewCounterVec("collab_transforms_total", "OT transform calls made by document owners.", "where"),
		Presence:   r.NewCounterVec("collab_presence_updates_total", "Cursor updates by outcome (broadcast at once or coalesced into a tick).", "outcome"),
		Failovers:  r.NewCounterVec("collab_failovers_total", "Documents opened on a new owner after the old owner's lease expired.", "to"),
		Snapshots:  r.NewCounterVec("collab_snapshots_total", "Snapshots written.", "node"),
		Compacted:  r.NewCounterVec("collab_log_entries_compacted_total", "Op log entries dropped after a snapshot.", "node"),
		CRDTOps:    r.NewCounterVec("collab_crdt_ops_total", "CRDT operations relayed.", "kind"),
		Lost:       r.NewCounterVec("collab_lost_acked_ops_total", "Acknowledged operations lost in a crash (only with ack-before-log).", "node"),
	}
}

func (m *Metrics) inc(c func(*Metrics) *CounterVec, n float64, labels ...string) {
	if m == nil || n == 0 {
		return
	}
	c(m).Add(n, labels...)
}

func (m *Metrics) observeOp(seconds float64) {
	if m != nil {
		m.OpLatency.Observe(seconds)
	}
}
