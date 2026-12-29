// Payments: a fake card gateway with idempotency keys, and the client the
// order saga uses, with a timeout, retries that reuse the key, and a circuit
// breaker.
//
// The dangerous case is a timeout after the gateway has already charged:
// the client does not know whether the money moved. Retrying with a NEW key
// charges the customer twice. Retrying with the SAME key (derived from the
// order id) makes the gateway return the first charge. Refunds work the
// same way, and a refund for a charge that never happened is answered "no
// charge", which is what lets the saga cancel an order whose payment
// outcome is unknown: it refunds by key and the gateway sorts it out. That
// answer is only safe if it also closes the key: a charge that is still on its
// way when the refund says "no charge" must be refused when it arrives, or the
// customer pays for a cancelled order. This gateway does that; with one that
// does not, a reconciliation job has to look again later.
//
// The gateway here answers at once and only reports how long a call would have
// taken. The engine makes its calls one after another inside Tick, and the
// timeout is checked after the call has returned. A client of a real gateway
// needs a deadline on every request (context.WithTimeout) and a bounded pool
// of workers, so that one slow call does not hold up the timers and dispatch.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"fmt"
	"sort"
	"sync"
	"time"
)

// Payment errors.
var (
	ErrDeclined       = errors.New("payment declined")
	ErrGatewayTimeout = errors.New("payment gateway timed out")
	ErrGatewayDown    = errors.New("payment gateway error")
	ErrBreakerOpen    = errors.New("payment circuit breaker open")
)

// GatewayOutcome is what the fake gateway does with one call.
type GatewayOutcome int

// Outcomes a test or simulation can plan.
const (
	OutcomeOK                  GatewayOutcome = iota
	OutcomeDecline                            // card declined (final for this key)
	OutcomeTimeoutAfterCharge                 // charged, but the answer is lost
	OutcomeTimeoutBeforeCharge                // never reached the gateway
	OutcomeError                              // 5xx, nothing charged
)

// Gateway is the payment provider as the client sees it. latency is how
// long the call took (simulated); the client applies its own timeout.
type Gateway interface {
	Charge(orderID, key string, amount Money) (chargeID string, latency time.Duration, err error)
	Refund(refundKey, chargeKey string, amount Money) (refundID string, noCharge bool, latency time.Duration, err error)
}

// ChargeRecord is one charge held by the fake gateway.
type ChargeRecord struct {
	ID       string `json:"id"`
	Key      string `json:"key"`
	OrderID  string `json:"order_id"`
	Amount   Money  `json:"amount_paise"`
	Refunded Money  `json:"refunded_paise"`
}

// FakeGateway is an in-memory gateway with idempotency keys. Plan decides
// the outcome of each call (nil: always OK) and Latency its duration (nil:
// 300 ms).
type FakeGateway struct {
	mu       sync.Mutex
	charges  map[string]*ChargeRecord // key -> charge
	declined map[string]bool          // keys that can never charge: card declined, or refunded before any charge
	refunds  map[string]string        // refund key -> refund id
	calls    map[string]int
	seq      int
	Plan     func(key string, attempt int) GatewayOutcome
	Latency  func(key string, attempt int) time.Duration
}

// NewFakeGateway creates an empty gateway.
func NewFakeGateway() *FakeGateway {
	return &FakeGateway{charges: map[string]*ChargeRecord{}, declined: map[string]bool{}, refunds: map[string]string{},
		calls: map[string]int{}}
}

func (g *FakeGateway) plan(key string) (GatewayOutcome, time.Duration) {
	g.calls[key]++
	n := g.calls[key]
	out, lat := OutcomeOK, 300*time.Millisecond
	if g.Plan != nil {
		out = g.Plan(key, n)
	}
	if g.Latency != nil {
		lat = g.Latency(key, n)
	}
	return out, lat
}

// Charge charges amount once per key.
func (g *FakeGateway) Charge(orderID, key string, amount Money) (string, time.Duration, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	out, lat := g.plan(key)
	if c, ok := g.charges[key]; ok && out != OutcomeTimeoutBeforeCharge && out != OutcomeError {
		return c.ID, lat, nil // replay: same key, same charge
	}
	if g.declined[key] {
		return "", lat, ErrDeclined
	}
	switch out {
	case OutcomeDecline:
		g.declined[key] = true
		return "", lat, ErrDeclined
	case OutcomeTimeoutBeforeCharge:
		return "", lat, ErrGatewayTimeout
	case OutcomeError:
		return "", lat, ErrGatewayDown
	}
	g.seq++
	c := &ChargeRecord{ID: fmt.Sprintf("ch_%05d", g.seq), Key: key, OrderID: orderID, Amount: amount}
	g.charges[key] = c
	if out == OutcomeTimeoutAfterCharge {
		return "", lat, ErrGatewayTimeout
	}
	return c.ID, lat, nil
}

// Refund refunds up to amount of the charge made with chargeKey, once per
// refundKey. With no such charge it answers noCharge and closes the charge
// key, so a charge that arrives later is refused.
func (g *FakeGateway) Refund(refundKey, chargeKey string, amount Money) (string, bool, time.Duration, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	out, lat := g.plan(refundKey)
	if id, ok := g.refunds[refundKey]; ok && out != OutcomeError {
		return id, false, lat, nil
	}
	switch out {
	case OutcomeTimeoutBeforeCharge:
		return "", false, lat, ErrGatewayTimeout
	case OutcomeError, OutcomeDecline:
		return "", false, lat, ErrGatewayDown
	}
	c, ok := g.charges[chargeKey]
	if !ok {
		g.declined[chargeKey] = true
		return "", true, lat, nil
	}
	if amount > c.Amount-c.Refunded {
		amount = c.Amount - c.Refunded
	}
	c.Refunded += amount
	g.seq++
	id := fmt.Sprintf("re_%05d", g.seq)
	g.refunds[refundKey] = id
	if out == OutcomeTimeoutAfterCharge {
		return "", false, lat, ErrGatewayTimeout
	}
	return id, false, lat, nil
}

// GatewayTotals summarises the gateway's books.
type GatewayTotals struct {
	Charges       int   `json:"charges"`
	Captured      Money `json:"captured_paise"`
	Refunded      Money `json:"refunded_paise"`
	DoubleCharged int   `json:"orders_charged_twice"`
	Calls         int   `json:"calls"`
}

// Totals returns the gateway's books; DoubleCharged counts orders with more
// than one charge.
func (g *FakeGateway) Totals() GatewayTotals {
	g.mu.Lock()
	defer g.mu.Unlock()
	var t GatewayTotals
	per := map[string]int{}
	for _, c := range g.charges {
		t.Charges++
		t.Captured += c.Amount
		t.Refunded += c.Refunded
		per[c.OrderID]++
	}
	for _, n := range per {
		if n > 1 {
			t.DoubleCharged++
		}
	}
	for _, n := range g.calls {
		t.Calls += n
	}
	return t
}

// ChargesFor returns the charges of one order, sorted by id.
func (g *FakeGateway) ChargesFor(orderID string) []ChargeRecord {
	g.mu.Lock()
	defer g.mu.Unlock()
	var out []ChargeRecord
	for _, c := range g.charges {
		if c.OrderID == orderID {
			out = append(out, *c)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

// Breaker is a consecutive-failure circuit breaker on the gateway.
type Breaker struct {
	Threshold int
	OpenFor   time.Duration
	failures  int
	openUntil time.Time
	halfOpen  bool
	probing   bool
	Opened    int
}

// State is closed, open or half_open at now.
func (b *Breaker) State(now time.Time) string {
	switch {
	case now.Before(b.openUntil):
		return "open"
	case b.halfOpen:
		return "half_open"
	default:
		return "closed"
	}
}

// Allow reports whether a call may go out at now.
func (b *Breaker) Allow(now time.Time) bool {
	if now.Before(b.openUntil) {
		return false
	}
	if b.halfOpen {
		if b.probing {
			return false
		}
		b.probing = true
	}
	return true
}

// Record notes a call's result (declines are successes for the breaker:
// the gateway answered).
func (b *Breaker) Record(now time.Time, ok bool) {
	if ok {
		b.failures, b.halfOpen, b.probing = 0, false, false
		return
	}
	b.failures++
	if b.halfOpen || (b.Threshold > 0 && b.failures >= b.Threshold) {
		b.openUntil = now.Add(b.OpenFor)
		b.halfOpen, b.probing = true, false
		b.failures = 0
		b.Opened++
	}
}

// PaymentClient calls the gateway with a timeout and a breaker. It is used
// by one engine at a time (the engine serialises calls per order, and the
// breaker has its own lock).
type PaymentClient struct {
	GW      Gateway
	Timeout time.Duration
	mu      sync.Mutex
	br      Breaker
}

// NewPaymentClient creates a client: 2 s timeout, breaker opens after 5
// failures in a row for 30 s.
func NewPaymentClient(gw Gateway) *PaymentClient {
	return &PaymentClient{GW: gw, Timeout: 2 * time.Second, br: Breaker{Threshold: 5, OpenFor: 30 * time.Second}}
}

// BreakerState returns the breaker state at now.
func (p *PaymentClient) BreakerState(now time.Time) string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.br.State(now)
}

// BreakerOpened counts how often the breaker opened.
func (p *PaymentClient) BreakerOpened() int {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.br.Opened
}

// Charge charges with the order's idempotency key. A call slower than the
// timeout counts as a timeout even if the gateway charged.
func (p *PaymentClient) Charge(now time.Time, orderID, key string, amount Money) (string, time.Duration, error) {
	p.mu.Lock()
	if !p.br.Allow(now) {
		p.mu.Unlock()
		return "", 0, ErrBreakerOpen
	}
	p.mu.Unlock()
	id, lat, err := p.GW.Charge(orderID, key, amount)
	if lat > p.Timeout {
		lat, id, err = p.Timeout, "", ErrGatewayTimeout
	}
	p.mu.Lock()
	p.br.Record(now, err == nil || errors.Is(err, ErrDeclined))
	p.mu.Unlock()
	return id, lat, err
}

// Refund refunds by charge key with its own idempotency key.
func (p *PaymentClient) Refund(now time.Time, refundKey, chargeKey string, amount Money) (string, bool, time.Duration, error) {
	p.mu.Lock()
	if !p.br.Allow(now) {
		p.mu.Unlock()
		return "", false, 0, ErrBreakerOpen
	}
	p.mu.Unlock()
	id, none, lat, err := p.GW.Refund(refundKey, chargeKey, amount)
	if lat > p.Timeout {
		lat, id, none, err = p.Timeout, "", false, ErrGatewayTimeout
	}
	p.mu.Lock()
	p.br.Record(now, err == nil)
	p.mu.Unlock()
	return id, none, lat, err
}
