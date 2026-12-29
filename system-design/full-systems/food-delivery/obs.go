// Observability wiring: the counters and histograms of the platform, with
// nil-safe helpers so the simulation can run engines without metrics.
//
// Author: Animesh Kumar Dubey

package delivery

// Buckets for durations measured in minutes (seconds as the unit).
var minuteBuckets = []float64{30, 60, 120, 300, 600, 900, 1200, 1800, 2400, 3600, 5400}

// Metrics are the platform's metrics.
type Metrics struct {
	Reg           *Registry
	OrdersPlaced  *CounterVec
	Transitions   *CounterVec
	Terminal      *CounterVec
	Payments      *CounterVec
	CouponResults *CounterVec
	InvResults    *CounterVec
	Assignments   *CounterVec
	AssignLatency *Histogram
	DeliveryTime  *Histogram
	ETAAbsError   *Histogram
	HTTPRequests  *CounterVec
	HTTPLatency   *HistogramVec
	Shed          *CounterVec
	RateLimited   *CounterVec
	MenuCache     *CounterVec
	OutboxSent    *CounterVec
}

// NewMetrics registers every metric in a new registry.
func NewMetrics() *Metrics {
	r := NewRegistry()
	return &Metrics{
		Reg:           r,
		OrdersPlaced:  r.NewCounterVec("orders_placed_total", "Orders accepted by POST /v1/orders (replays not counted).", "city"),
		Transitions:   r.NewCounterVec("order_transitions_total", "Order state transitions by target state.", "to"),
		Terminal:      r.NewCounterVec("orders_finished_total", "Orders that reached a terminal state.", "state"),
		Payments:      r.NewCounterVec("payment_calls_total", "Gateway calls by operation and outcome.", "op", "outcome"),
		CouponResults: r.NewCounterVec("coupon_redemptions_total", "Coupon redemption attempts by result.", "result"),
		InvResults:    r.NewCounterVec("inventory_reservations_total", "Limited-item reservations by result.", "result"),
		Assignments:   r.NewCounterVec("rider_assignments_total", "Rider jobs assigned, solo or stacked (two orders).", "kind"),
		AssignLatency: r.NewHistogram("assignment_latency_seconds", "Time from when an order was worth assigning to a rider being assigned: from acceptance, or for batched dispatch from 12 minutes before the food is expected.", minuteBuckets),
		DeliveryTime:  r.NewHistogram("delivery_duration_seconds", "Time from order placed to delivered.", minuteBuckets),
		ETAAbsError:   r.NewHistogram("eta_abs_error_seconds", "Absolute error of the delivery time promised at placement.", minuteBuckets),
		HTTPRequests:  r.NewCounterVec("http_requests_total", "HTTP responses by route and status code.", "route", "code"),
		HTTPLatency:   r.NewHistogramVec("http_request_duration_seconds", "HTTP request latency by route.", "route", nil),
		Shed:          r.NewCounterVec("requests_shed_total", "Requests refused by load shedding, by priority class.", "class"),
		RateLimited:   r.NewCounterVec("requests_rate_limited_total", "Requests refused by a per-customer rate limit.", "route"),
		MenuCache:     r.NewCounterVec("menu_cache_reads_total", "Menu reads by cache outcome.", "outcome"),
		OutboxSent:    r.NewCounterVec("outbox_published_total", "Outbox events published to consumers.", "city"),
	}
}

func (m *Metrics) placed(city string) {
	if m != nil {
		m.OrdersPlaced.Inc(city)
		m.Transitions.Inc(string(Placed))
	}
}

func (m *Metrics) transition(to State) {
	if m != nil {
		m.Transitions.Inc(string(to))
	}
}

func (m *Metrics) terminal(s State) {
	if m != nil {
		m.Terminal.Inc(string(s))
	}
}

func (m *Metrics) payment(op, outcome string) {
	if m != nil {
		m.Payments.Inc(op, outcome)
	}
}

func (m *Metrics) coupon(result string) {
	if m != nil {
		m.CouponResults.Inc(result)
	}
}

func (m *Metrics) inventory(result string) {
	if m != nil {
		m.InvResults.Inc(result)
	}
}

func (m *Metrics) assignment(kind string) {
	if m != nil {
		m.Assignments.Inc(kind)
	}
}

func (m *Metrics) assignLatency(sec float64) {
	if m != nil {
		m.AssignLatency.Observe(sec)
	}
}

func (m *Metrics) delivered(sec float64) {
	if m != nil {
		m.DeliveryTime.Observe(sec)
	}
}
