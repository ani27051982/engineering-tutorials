// The order service of one city partition: the order saga, restaurant and
// rider actions, timers and dispatch.
//
// The saga for one order (orchestrated here, step by step):
//
//  1. place: price the cart, reserve limited items, redeem the coupon,
//     write the order (placed, payment pending) and an outbox event, all
//     in one critical section. Answer the customer at once.
//  2. charge: on the next tick, charge the card with key "<order>:charge".
//     Declined: cancel (release items and coupon). Timeout or 5xx: retry
//     with the SAME key after a jittered backoff; after PayMaxAttempts, or
//     PayDeadline after placement, cancel and refund by key (the gateway
//     answers "no charge" if nothing was taken).
//  3. restaurant: the tablet accepts (placed -> accepted -> preparing) or
//     rejects. No answer within AcceptTimeout: auto-reject. Reject after a
//     capture is the classic compensation: cancel, release, refund. Once the
//     kitchen has started, the portion is gone and stays off the menu even if
//     the order is refunded.
//  4. rider: dispatch assigns a rider in a batch window; the rider picks up
//     when the food is ready and delivers. A rider who goes silent before
//     pickup is replaced; after pickup the order is refunded if the rider
//     stays silent past RiderSilentAfterPickup. An order that is still not
//     delivered MaxOrderTime after acceptance (a kitchen that never marks the
//     food ready, a rider who never presses deliver) is refunded too.
//
// Every step is idempotent (keys, per-order reservations) so a crash and a
// replay of any step, or a duplicate request, changes nothing twice. All
// state of a city sits behind one mutex, the in-process stand-in for "one
// primary database partition per city"; gateway calls are made outside it.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"math"
	"math/rand/v2"
	"sort"
	"strings"
	"sync"
	"time"
)

// Engine errors (mapped to HTTP status codes by the service).
var (
	ErrNotPaid        = errors.New("payment not captured yet")
	ErrAcceptTimedOut = errors.New("acceptance window expired; the order was auto-rejected")
	ErrWrongActor     = errors.New("order does not belong to this restaurant, rider or customer")
	ErrTooLate        = errors.New("too late for this action in the current state")
	ErrWrongCity      = errors.New("restaurant is in another city")
	ErrBadLocation    = errors.New("latitude must be -90 to 90 and longitude -180 to 180")
	ErrKeyReused      = errors.New("this Idempotency-Key was used for a different order")
	ErrPriceChanged   = errors.New("the price went up since the quote")
)

// EngineConfig tunes one city's order service.
type EngineConfig struct {
	AcceptTimeout           time.Duration
	Dispatch                DispatchConfig
	RiderSilentBeforePickup time.Duration
	RiderSilentAfterPickup  time.Duration
	RiderIdleOffline        time.Duration
	NoRiderTimeout          time.Duration
	MaxOrderTime            time.Duration // acceptance to delivery; 0 = no limit
	PayMaxAttempts          int
	PayDeadline             time.Duration // placement to capture; 0 = no limit
	PayBackoff              time.Duration
	PayMaxBackoff           time.Duration
	RiderShards             int
	LearnETA                bool
	Seed                    uint64
	SurgeRadiusKm           float64
}

// DefaultEngineConfig is what the service runs with.
func DefaultEngineConfig() EngineConfig {
	return EngineConfig{AcceptTimeout: 3 * time.Minute, Dispatch: DefaultDispatch(),
		RiderSilentBeforePickup: 90 * time.Second, RiderSilentAfterPickup: 10 * time.Minute,
		RiderIdleOffline: 5 * time.Minute, NoRiderTimeout: 45 * time.Minute, MaxOrderTime: 2 * time.Hour,
		PayMaxAttempts: 6, PayDeadline: 10 * time.Minute, PayBackoff: time.Second, PayMaxBackoff: 30 * time.Second, RiderShards: 8, LearnETA: true, Seed: 1,
		SurgeRadiusKm: 3}
}

// Rider is a delivery partner known to a city.
type Rider struct {
	ID        string
	Orders    []string
	online    bool
	busySince time.Time
	BusyTotal time.Duration
}

// EngineStats are the numbers a simulation reports.
type EngineStats struct {
	Placed, Delivered, CancelledFree, Refunded int
	AutoRejected, RestaurantRejected           int
	CustomerCancelled                          int
	PaymentDeclined, PaymentGaveUp             int
	RiderReassigned, RiderLost, NoRider        int
	Overdue                                    int
	PayCalls, PayRetries, BreakerSkips         int
	Assignments, StackedJobs                   int
	SoldOut, CouponRejected                    int
	AssignLatencySec, DeliveryMin, FoodWaitMin []float64
	AssignSinceAcceptSec                       []float64
	PlacedPerMinute                            map[int]int
}

// Engine is the order service of one city.
type Engine struct {
	mu      sync.Mutex
	City    string
	Code    string
	cfg     EngineConfig
	clock   Clock
	cat     *Catalogue
	Inv     *Inventory
	Coupons *Coupons
	Pay     *PaymentClient
	Riders  *RiderIndex
	Outbox  *Outbox
	ETA     *ETAModel
	Calib   *Calibration
	m       *Metrics
	log     *slog.Logger

	rmu           sync.RWMutex
	known         map[string]bool
	riders        map[string]*Rider
	orders        map[string]*Order
	active        map[string]bool
	idem          map[idemKey]idemEntry
	watchers      map[string]chan struct{}
	rng           *rand.Rand
	seq           int
	nextDisp      time.Time
	placedAt      []time.Time
	stats         EngineStats
	graceFrom     time.Time
	lastIdleCheck time.Time
	surge         map[string]surgeEntry
}

// idemKey is one customer's key. The two parts stay apart: joined into one
// string, customer "a|b" with key "c" and customer "a" with key "b|c" would
// share an entry.
type idemKey struct{ customer, key string }

// idemEntry remembers which order a key made and for which request.
type idemEntry struct {
	orderID string
	body    [sha256.Size]byte
}

// fingerprint identifies the content of a request (the key is not part of it).
func (r PlaceRequest) fingerprint() [sha256.Size]byte {
	data, _ := json.Marshal(r)
	return sha256.Sum256(data)
}

// EngineDeps are the shared parts an engine is built from.
type EngineDeps struct {
	Catalogue *Catalogue
	Gateway   Gateway
	Clock     Clock
	Metrics   *Metrics
	Logger    *slog.Logger
}

// NewEngine creates the order service of one city.
func NewEngine(city, code string, cfg EngineConfig, d EngineDeps) *Engine {
	e := &Engine{City: city, Code: code, cfg: cfg, clock: clockOrReal(d.Clock), cat: d.Catalogue,
		Inv: NewInventory(), Coupons: NewCoupons(), Pay: NewPaymentClient(d.Gateway),
		Riders: NewRiderIndex(cfg.RiderShards), Outbox: NewOutbox(code), ETA: NewETAModel(cfg.LearnETA),
		m: d.Metrics, log: d.Logger, known: map[string]bool{}, riders: map[string]*Rider{}, orders: map[string]*Order{},
		active: map[string]bool{}, idem: map[idemKey]idemEntry{}, watchers: map[string]chan struct{}{}, surge: map[string]surgeEntry{},
		rng: rand.New(rand.NewPCG(cfg.Seed, 99)), stats: EngineStats{PlacedPerMinute: map[int]int{}}}
	var hist *Histogram
	if d.Metrics != nil {
		hist = d.Metrics.ETAAbsError
	}
	e.Calib = NewCalibration(hist)
	itemEvent := func(typ string) func(string) {
		return func(key string) {
			rid, item, _ := strings.Cut(key, "/")
			e.Outbox.Append("", typ, e.clock.Now(), map[string]string{"restaurant_id": rid, "item_id": item})
		}
	}
	e.Inv.onSold, e.Inv.onBack = itemEvent("item.sold_out"), itemEvent("item.available")
	return e
}

// Config returns the engine configuration.
func (e *Engine) Config() EngineConfig { return e.cfg }

// Clock returns the engine clock.
func (e *Engine) Clock() Clock { return e.clock }

// RegisterRider adds a rider at a starting position.
func (e *Engine) RegisterRider(id string, p Point) {
	e.mu.Lock()
	e.riders[id] = &Rider{ID: id, online: true}
	e.mu.Unlock()
	e.rmu.Lock()
	e.known[id] = true
	e.rmu.Unlock()
	e.Riders.Update(id, p, 0, e.clock.Now())
}

// SetupLimited registers a limited item's stock.
func (e *Engine) SetupLimited(restaurantID, itemID string, n int) { e.Inv.Set(restaurantID, itemID, n) }

// ---------------------------------------------------------------------------
// customer: place, cancel, read
// ---------------------------------------------------------------------------

// PlaceRequest is a new order.
type PlaceRequest struct {
	CustomerID     string `json:"customer_id"`
	RestaurantID   string `json:"restaurant_id"`
	Lines          []Line `json:"items"`
	Drop           Point  `json:"drop"`
	Coupon         string `json:"coupon,omitempty"`
	ExpectedTotal  Money  `json:"expected_total_paise,omitempty"` // the total the customer saw; a higher one is refused
	IdempotencyKey string `json:"-"`
}

// Quote prices a cart without side effects. It checks neither opening hours
// nor the delivery radius, and holds nothing: only PlaceOrder decides. A
// coupon the order would refuse is reported in CouponError.
func (e *Engine) Quote(req PlaceRequest) (Quote, error) {
	r, ok := e.cat.ref(req.RestaurantID)
	if !ok {
		return Quote{}, ErrNotFound
	}
	if r.City != e.City {
		return Quote{}, ErrWrongCity
	}
	if !req.Drop.Valid() {
		return Quote{}, ErrBadLocation
	}
	var cp *Coupon
	var couponErr error
	if req.Coupon != "" {
		if couponErr = e.Coupons.Check(req.Coupon, req.CustomerID); couponErr == nil {
			c, _ := e.Coupons.Get(req.Coupon)
			cp = &c
		}
	}
	e.mu.Lock()
	surge := e.surgeLocked(r.Loc)
	e.mu.Unlock()
	q, err := PriceCart(r, req.Lines, req.Drop, surge, cp)
	if err == nil && couponErr != nil {
		q.Coupon, q.CouponError = req.Coupon, couponErr.Error()
	}
	return q, err
}

// PlaceOrder runs step 1 of the saga. replay is true when the idempotency
// key was seen before (the first order is returned). The same key with a
// different request is refused: answering with the first order would lose the
// second one without a word.
func (e *Engine) PlaceOrder(req PlaceRequest) (o Order, replay bool, err error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.clock.Now()
	ik, body := idemKey{req.CustomerID, req.IdempotencyKey}, req.fingerprint()
	if req.IdempotencyKey != "" {
		if first, ok := e.idem[ik]; ok {
			if first.body != body {
				return Order{}, false, ErrKeyReused
			}
			return e.orders[first.orderID].copy(), true, nil
		}
	}
	r, ok := e.cat.ref(req.RestaurantID)
	if !ok {
		return Order{}, false, ErrNotFound
	}
	if r.City != e.City {
		return Order{}, false, ErrWrongCity
	}
	if !req.Drop.Valid() {
		return Order{}, false, ErrBadLocation
	}
	if !r.OpenAt(now) {
		return Order{}, false, ErrClosed
	}
	if DistanceKm(r.Loc, req.Drop) > r.RadiusKm {
		return Order{}, false, ErrNotServiceable
	}
	var cp *Coupon
	if req.Coupon != "" {
		c, ok := e.Coupons.Get(req.Coupon)
		if !ok {
			return Order{}, false, ErrCouponUnknown
		}
		cp = &c
	}
	q, err := PriceCart(r, req.Lines, req.Drop, e.surgeLocked(r.Loc), cp)
	if err != nil {
		return Order{}, false, err
	}
	if q.CouponError != "" {
		e.stats.CouponRejected++
		e.m.coupon("below_minimum")
		return Order{}, false, ErrCouponMinOrder
	}
	if req.ExpectedTotal > 0 && q.Total > req.ExpectedTotal {
		return Order{}, false, fmt.Errorf("%w: now %d paise", ErrPriceChanged, q.Total)
	}
	e.seq++
	id := fmt.Sprintf("%s-o%06d", e.Code, e.seq)
	if err := e.Inv.Reserve(id, r.ID, req.Lines); err != nil {
		e.stats.SoldOut++
		e.m.inventory("sold_out")
		return Order{}, false, err
	}
	e.m.inventory("reserved")
	if cp != nil {
		if err := e.Coupons.Redeem(cp.Code, req.CustomerID, id); err != nil {
			e.Inv.Release(id)
			e.stats.CouponRejected++
			e.m.coupon(couponResult(err))
			return Order{}, false, err
		}
		e.m.coupon("redeemed")
	}
	pred := e.ETA.PredictMinutes(r, req.Drop)
	raw := e.ETA.RawMinutes(r, req.Drop)
	ord := &Order{ID: id, City: e.City, CustomerID: req.CustomerID, RestaurantID: r.ID, Lines: append([]Line(nil), req.Lines...),
		Drop: req.Drop, Quote: q, State: Placed, Payment: PayPending, Version: 1, PlacedAt: now,
		ETA: now.Add(time.Duration(pred * float64(time.Minute))), nextPayAt: now, predictedMin: pred, predictedRaw: raw}
	if cp != nil {
		ord.Quote.Coupon = cp.Code
	}
	e.orders[id] = ord
	e.active[id] = true
	if req.IdempotencyKey != "" {
		e.idem[ik] = idemEntry{orderID: id, body: body}
	}
	e.placedAt = append(e.lastMinuteLocked(now), now)
	e.stats.Placed++
	e.stats.PlacedPerMinute[int(now.Sub(Epoch).Minutes())]++
	e.Outbox.Append(id, "order.placed", now, map[string]string{"restaurant_id": r.ID, "total_paise": fmt.Sprint(q.Total)})
	e.m.placed(e.Code)
	e.logf(id, "order placed", "restaurant_id", r.ID, "total_paise", q.Total)
	e.changed(ord, now)
	return ord.copy(), false, nil
}

func couponResult(err error) string {
	switch {
	case errors.Is(err, ErrCouponExhausted):
		return "exhausted"
	case errors.Is(err, ErrCouponUsed):
		return "already_used"
	}
	return "invalid"
}

// Cancel is a customer cancellation, allowed until the restaurant accepts.
func (e *Engine) Cancel(customerID, orderID string) (Order, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	o, ok := e.orders[orderID]
	if !ok {
		return Order{}, ErrNotFound
	}
	if o.CustomerID != customerID {
		return Order{}, ErrWrongActor
	}
	if o.State != Placed {
		return o.copy(), ErrTooLate
	}
	e.stats.CustomerCancelled++
	e.cancelLocked(o, e.clock.Now(), "customer_cancelled")
	return o.copy(), nil
}

// Get returns an order.
func (e *Engine) Get(orderID string) (Order, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	o, ok := e.orders[orderID]
	if !ok {
		return Order{}, ErrNotFound
	}
	return o.copy(), nil
}

// Watch returns a channel closed at the order's next change (long-poll). For
// a finished order, which never changes again, it is closed already.
func (e *Engine) Watch(orderID string) (<-chan struct{}, int, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	o, ok := e.orders[orderID]
	if !ok {
		return nil, 0, ErrNotFound
	}
	ch, ok := e.watchers[orderID]
	if !ok {
		ch = make(chan struct{})
		if o.Terminal() {
			close(ch)
			return ch, o.Version, nil
		}
		e.watchers[orderID] = ch
	}
	return ch, o.Version, nil
}

// TrackView is what the tracking screen shows.
type TrackView struct {
	OrderID  string    `json:"order_id"`
	State    State     `json:"state"`
	Version  int       `json:"version"`
	Rider    *RiderPos `json:"rider,omitempty"`
	ETAMin   float64   `json:"eta_minutes"`
	Promised time.Time `json:"promised_by"`
}

// Track returns the live view of an order.
func (e *Engine) Track(orderID string) (TrackView, error) {
	e.mu.Lock()
	o, ok := e.orders[orderID]
	if !ok {
		e.mu.Unlock()
		return TrackView{}, ErrNotFound
	}
	v := TrackView{OrderID: o.ID, State: o.State, Version: o.Version, Promised: o.ETA}
	rid, state, expect, drop, restID := o.RiderID, o.State, o.ExpectReady, o.Drop, o.RestaurantID
	now := e.clock.Now()
	e.mu.Unlock()
	r, _ := e.cat.ref(restID)
	var rp *RiderPos
	if rid != "" {
		if p, ok := e.Riders.Get(rid); ok {
			rp = &p
		}
	}
	v.Rider = rp
	rest := 0.0
	switch state {
	case Placed, Accepted, Preparing, Ready:
		prep := math.Max(0, expect.Sub(now).Minutes())
		if state == Placed {
			prep = AcceptAllowanceMin + e.ETA.PrepEstimate(r)
		}
		toRest := 0.0
		if rp != nil {
			toRest = TravelMinutes(rp.Loc, r.Loc)
		}
		rest = math.Max(prep, toRest) + TravelMinutes(r.Loc, drop) + HandoffMin
	case PickedUp:
		from := r.Loc
		if rp != nil {
			from = rp.Loc
		}
		rest = TravelMinutes(from, drop) + HandoffMin
	}
	v.ETAMin = round1(rest)
	return v, nil
}

// ---------------------------------------------------------------------------
// restaurant tablet
// ---------------------------------------------------------------------------

// PendingForRestaurant lists a restaurant's orders that need its action
// (paid and waiting for acceptance, or preparing), sorted by id.
func (e *Engine) PendingForRestaurant(restaurantID string) []Order {
	e.mu.Lock()
	defer e.mu.Unlock()
	var out []Order
	for id := range e.active {
		o := e.orders[id]
		if o.RestaurantID != restaurantID {
			continue
		}
		if (o.State == Placed && o.Payment == PayCaptured) || o.State == Preparing {
			out = append(out, o.copy())
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

func (e *Engine) restaurantOrder(restaurantID, orderID string) (*Order, error) {
	o, ok := e.orders[orderID]
	if !ok {
		return nil, ErrNotFound
	}
	if o.RestaurantID != restaurantID {
		return nil, ErrWrongActor
	}
	return o, nil
}

// Accept is the restaurant accepting a paid order with its preparation
// estimate (0: the restaurant's usual time). While the platform learns
// preparation times it plans with its own estimate and ignores the tablet's.
func (e *Engine) Accept(restaurantID, orderID string, prepMin float64) (Order, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.clock.Now()
	o, err := e.restaurantOrder(restaurantID, orderID)
	if err != nil {
		return Order{}, err
	}
	if o.State != Placed {
		return o.copy(), ErrTooLate
	}
	if o.Payment != PayCaptured {
		return o.copy(), ErrNotPaid
	}
	if !now.Before(o.acceptDeadline) {
		e.stats.AutoRejected++
		e.cancelLocked(o, now, "restaurant_timeout")
		return o.copy(), ErrAcceptTimedOut
	}
	r, _ := e.cat.ref(restaurantID)
	if prepMin <= 0 {
		prepMin = r.PrepMin
	}
	if e.ETA.Learn {
		prepMin = e.ETA.PrepEstimate(r)
	}
	_ = o.move(Accepted, now, "")
	_ = o.move(Preparing, now, "kitchen started")
	o.acceptedAt, o.eligibleAt = now, now
	o.ExpectReady = now.Add(time.Duration(prepMin * float64(time.Minute)))
	e.Outbox.Append(o.ID, "order.accepted", now, nil)
	e.m.transition(Accepted)
	e.m.transition(Preparing)
	e.logf(o.ID, "order accepted", "prep_minutes", round1(prepMin))
	e.changed(o, now)
	return o.copy(), nil
}

// Reject is the restaurant refusing an order (out of stock, closing).
func (e *Engine) Reject(restaurantID, orderID, reason string) (Order, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	o, err := e.restaurantOrder(restaurantID, orderID)
	if err != nil {
		return Order{}, err
	}
	if o.State != Placed {
		return o.copy(), ErrTooLate
	}
	if reason == "" {
		reason = "restaurant_rejected"
	}
	e.stats.RestaurantRejected++
	e.cancelLocked(o, e.clock.Now(), reason)
	return o.copy(), nil
}

// MarkReady is the kitchen finishing the food.
func (e *Engine) MarkReady(restaurantID, orderID string) (Order, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.clock.Now()
	o, err := e.restaurantOrder(restaurantID, orderID)
	if err != nil {
		return Order{}, err
	}
	if err := o.move(Ready, now, ""); err != nil {
		return o.copy(), ErrTooLate
	}
	o.readyAt = now
	if r, ok := e.cat.ref(restaurantID); ok {
		e.ETA.ObservePrep(r, now.Sub(o.acceptedAt).Minutes())
	}
	e.Outbox.Append(o.ID, "order.ready", now, nil)
	e.m.transition(Ready)
	e.logf(o.ID, "order ready", "prep_minutes", round1(now.Sub(o.acceptedAt).Minutes()))
	e.changed(o, now)
	return o.copy(), nil
}

// ---------------------------------------------------------------------------
// rider app
// ---------------------------------------------------------------------------

// Location ingests a rider position. It does not take the city lock: the
// index is sharded by cell and has its own locks.
func (e *Engine) Location(riderID string, p Point, seq int64) (bool, error) {
	e.rmu.RLock()
	ok := e.known[riderID]
	e.rmu.RUnlock()
	if !ok {
		return false, ErrNotFound
	}
	if !p.Valid() {
		return false, ErrBadLocation
	}
	return e.Riders.Update(riderID, p, seq, e.clock.Now()), nil
}

// RiderTask is one order on a rider's list.
type RiderTask struct {
	OrderID      string    `json:"order_id"`
	State        State     `json:"state"`
	RestaurantID string    `json:"restaurant_id"`
	Pickup       Point     `json:"pickup"`
	Drop         Point     `json:"drop"`
	ExpectReady  time.Time `json:"expected_ready_at"`
	BatchedWith  string    `json:"batched_with,omitempty"`
}

// Assignments lists a rider's current orders in pickup order.
func (e *Engine) Assignments(riderID string) ([]RiderTask, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	rd, ok := e.riders[riderID]
	if !ok {
		return nil, ErrNotFound
	}
	out := []RiderTask{}
	for _, id := range rd.Orders {
		o := e.orders[id]
		r, _ := e.cat.ref(o.RestaurantID)
		out = append(out, RiderTask{OrderID: id, State: o.State, RestaurantID: o.RestaurantID, Pickup: r.Loc, Drop: o.Drop,
			ExpectReady: o.ExpectReady, BatchedWith: o.BundleWith})
	}
	return out, nil
}

func (e *Engine) riderOrder(riderID, orderID string) (*Order, error) {
	o, ok := e.orders[orderID]
	if !ok {
		return nil, ErrNotFound
	}
	if o.RiderID != riderID {
		return nil, ErrWrongActor
	}
	return o, nil
}

// Pickup is the rider collecting ready food.
func (e *Engine) Pickup(riderID, orderID string) (Order, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.clock.Now()
	o, err := e.riderOrder(riderID, orderID)
	if err != nil {
		return Order{}, err
	}
	if err := o.move(PickedUp, now, ""); err != nil {
		return o.copy(), ErrTooLate
	}
	o.pickedAt = now
	e.stats.FoodWaitMin = append(e.stats.FoodWaitMin, now.Sub(o.readyAt).Minutes())
	e.Outbox.Append(o.ID, "order.picked_up", now, map[string]string{"rider_id": riderID})
	e.m.transition(PickedUp)
	e.logf(o.ID, "order picked up", "rider_id", riderID)
	e.changed(o, now)
	return o.copy(), nil
}

// Deliver is the rider handing over the food.
func (e *Engine) Deliver(riderID, orderID string) (Order, error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.clock.Now()
	o, err := e.riderOrder(riderID, orderID)
	if err != nil {
		return Order{}, err
	}
	if err := o.move(Delivered, now, ""); err != nil {
		return o.copy(), ErrTooLate
	}
	actual := now.Sub(o.PlacedAt).Minutes()
	e.Calib.Record(o.predictedMin, actual)
	e.ETA.ObserveDelivery(o.predictedRaw, actual)
	e.stats.Delivered++
	e.stats.DeliveryMin = append(e.stats.DeliveryMin, actual)
	e.m.delivered(actual * 60)
	e.releaseRider(riderID, o.ID, now)
	e.Outbox.Append(o.ID, "order.delivered", now, nil)
	e.m.transition(Delivered)
	e.logf(o.ID, "order delivered", "minutes", round1(actual))
	e.changed(o, now)
	return o.copy(), nil
}

func (e *Engine) releaseRider(riderID, orderID string, now time.Time) {
	rd := e.riders[riderID]
	if rd == nil {
		return
	}
	for i, id := range rd.Orders {
		if id == orderID {
			rd.Orders = append(rd.Orders[:i:i], rd.Orders[i+1:]...)
			break
		}
	}
	if len(rd.Orders) == 0 && !rd.busySince.IsZero() {
		rd.BusyTotal += now.Sub(rd.busySince)
		rd.busySince = time.Time{}
	}
}

// ---------------------------------------------------------------------------
// compensation
// ---------------------------------------------------------------------------

// cancelLocked moves an order to cancelled and runs the compensations:
// release items and coupon, free the rider, refund if money may have moved.
// Items go back on sale only if the kitchen had not started: food that was
// cooked, or carried away by a lost rider, cannot be sold a second time.
func (e *Engine) cancelLocked(o *Order, now time.Time, reason string) {
	cooking := o.State != Placed
	if err := o.move(Cancelled, now, reason); err != nil {
		return
	}
	o.Reason = reason
	if !cooking {
		e.Inv.Release(o.ID)
	}
	e.Coupons.Release(o.ID)
	switch o.Payment {
	case PayCaptured:
		o.Payment, o.nextPayAt = PayRefundPending, now
	case PayPending:
		if o.PayAttempts == 0 && !o.paying {
			o.Payment = PayNone // no charge was ever attempted
		} else {
			o.Payment, o.nextPayAt = PayRefundPending, now // outcome unknown: refund by key
		}
	}
	if o.RiderID != "" {
		e.releaseRider(o.RiderID, o.ID, now)
	}
	e.Outbox.Append(o.ID, "order.cancelled", now, map[string]string{"reason": reason})
	e.m.transition(Cancelled)
	e.logf(o.ID, "order cancelled", "reason", reason, "payment", o.Payment)
	e.changed(o, now)
}

// changed wakes long-pollers and retires terminal orders.
func (e *Engine) changed(o *Order, now time.Time) {
	if ch, ok := e.watchers[o.ID]; ok {
		close(ch)
		delete(e.watchers, o.ID)
	}
	if o.Terminal() && e.active[o.ID] {
		delete(e.active, o.ID)
		switch o.State {
		case Delivered:
		case Refunded:
			e.stats.Refunded++
		default:
			e.stats.CancelledFree++
		}
		e.m.terminal(o.State)
	}
}

func (e *Engine) logf(orderID, msg string, kv ...any) {
	if e.log == nil {
		return
	}
	e.log.Info(msg, append([]any{"city", e.City, "order_id", orderID}, kv...)...)
}

// ---------------------------------------------------------------------------
// timers: payments, refunds, acceptance, rider liveness, dispatch
// ---------------------------------------------------------------------------

type payJob struct {
	id, key, refundKey string
	amount             Money
	refund             bool
}

// Tick runs every due timer once. It is safe to call concurrently.
func (e *Engine) Tick() {
	now := e.clock.Now()
	e.expirePayments(now)
	e.runPayments(now)
	e.mu.Lock()
	defer e.mu.Unlock()
	ids := e.activeIDs()
	for _, id := range ids {
		o := e.orders[id]
		if o.State == Placed && o.Payment == PayCaptured && !now.Before(o.acceptDeadline) {
			e.stats.AutoRejected++
			e.cancelLocked(o, now, "restaurant_timeout")
		}
	}
	e.checkRidersLocked(now, ids)
	for _, id := range ids {
		o := e.orders[id]
		if (o.State == Accepted || o.State == Preparing || o.State == Ready) && o.RiderID == "" &&
			now.Sub(o.acceptedAt) >= e.cfg.NoRiderTimeout {
			e.stats.NoRider++
			e.cancelLocked(o, now, "no_rider")
		}
		if !o.acceptedAt.IsZero() && e.cfg.MaxOrderTime > 0 && now.Sub(o.acceptedAt) >= e.cfg.MaxOrderTime && CanMove(o.State, Cancelled) {
			e.stats.Overdue++
			e.cancelLocked(o, now, "overdue")
		}
	}
	d := e.cfg.Dispatch
	if d.Strategy == Greedy || d.Window <= 0 || !now.Before(e.nextDisp) {
		e.dispatchLocked(now)
		if d.Window > 0 {
			if e.nextDisp.IsZero() {
				e.nextDisp = now
			}
			for !now.Before(e.nextDisp) {
				e.nextDisp = e.nextDisp.Add(d.Window)
			}
		}
	}
}

func (e *Engine) activeIDs() []string {
	ids := make([]string, 0, len(e.active))
	for id := range e.active {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	return ids
}

// expirePayments gives up on orders whose payment is still open PayDeadline
// after placement. While the breaker is open an order makes no attempts, so
// the limit on attempts alone could leave it waiting for hours and charge the
// customer long after they have eaten elsewhere.
func (e *Engine) expirePayments(now time.Time) {
	if e.cfg.PayDeadline <= 0 {
		return
	}
	e.mu.Lock()
	defer e.mu.Unlock()
	for _, id := range e.activeIDs() {
		if o := e.orders[id]; o.State == Placed && o.Payment == PayPending && now.Sub(o.PlacedAt) >= e.cfg.PayDeadline {
			e.stats.PaymentGaveUp++
			e.cancelLocked(o, now, "payment_unavailable")
		}
	}
}

func (e *Engine) runPayments(now time.Time) {
	e.mu.Lock()
	var jobs []payJob
	for _, id := range e.activeIDs() {
		o := e.orders[id]
		if !o.paying && !o.nextPayAt.IsZero() && !now.Before(o.nextPayAt) {
			switch {
			case o.State == Placed && o.Payment == PayPending:
				jobs = append(jobs, payJob{id: id, key: id + ":charge", amount: o.Quote.Total})
			case o.Payment == PayRefundPending:
				jobs = append(jobs, payJob{id: id, key: id + ":charge", refundKey: id + ":refund", amount: o.Quote.Total, refund: true})
			default:
				continue
			}
			o.paying = true // one gateway call per order at a time
		}
	}
	e.mu.Unlock()
	for _, j := range jobs {
		if j.refund {
			rid, none, _, err := e.Pay.Refund(now, j.refundKey, j.key, j.amount)
			e.applyRefund(j, rid, none, err, now)
		} else {
			cid, lat, err := e.Pay.Charge(now, j.id, j.key, j.amount)
			e.applyCharge(j, cid, lat, err, now)
		}
	}
}

func (e *Engine) backoff(attempt int) time.Duration {
	d := e.cfg.PayBackoff << min(attempt-1, 10)
	if d > e.cfg.PayMaxBackoff {
		d = e.cfg.PayMaxBackoff
	}
	return time.Duration(float64(d) * (0.5 + e.rng.Float64())) // +-50% jitter
}

func (e *Engine) applyCharge(j payJob, chargeID string, lat time.Duration, err error, now time.Time) {
	e.mu.Lock()
	defer e.mu.Unlock()
	o := e.orders[j.id]
	o.paying = false
	if errors.Is(err, ErrBreakerOpen) {
		e.stats.BreakerSkips++
		e.m.payment("charge", "breaker_open")
	} else {
		o.PayAttempts++
		e.stats.PayCalls++
		if o.PayAttempts > 1 {
			e.stats.PayRetries++
		}
	}
	if o.Payment != PayPending || o.State != Placed {
		// cancelled while the call was in flight: the refund step (by key)
		// settles whatever the gateway did
		if o.Payment == PayRefundPending {
			o.nextPayAt = now
		}
		return
	}
	switch {
	case err == nil:
		o.Payment, o.ChargeID = PayCaptured, chargeID
		o.acceptDeadline = now.Add(lat).Add(e.cfg.AcceptTimeout)
		o.nextPayAt = time.Time{}
		o.Version++
		e.m.payment("charge", "captured")
		e.Outbox.Append(o.ID, "order.paid", now, map[string]string{"charge_id": chargeID})
		e.logf(o.ID, "payment captured", "charge_id", chargeID, "attempt", o.PayAttempts)
		e.changed(o, now)
	case errors.Is(err, ErrDeclined):
		o.Payment = PayFailed
		e.stats.PaymentDeclined++
		e.m.payment("charge", "declined")
		e.cancelLocked(o, now, "payment_declined")
	case errors.Is(err, ErrBreakerOpen):
		o.nextPayAt = now.Add(e.backoff(max(1, o.PayAttempts)))
	default:
		e.m.payment("charge", "timeout_or_error")
		if o.PayAttempts >= e.cfg.PayMaxAttempts {
			e.stats.PaymentGaveUp++
			e.cancelLocked(o, now, "payment_unavailable")
			return
		}
		o.nextPayAt = now.Add(e.backoff(o.PayAttempts))
	}
}

func (e *Engine) applyRefund(j payJob, refundID string, noCharge bool, err error, now time.Time) {
	e.mu.Lock()
	defer e.mu.Unlock()
	o := e.orders[j.id]
	o.paying = false
	if err != nil {
		e.m.payment("refund", "retry")
		o.nextPayAt = now.Add(e.backoff(3))
		return
	}
	o.nextPayAt = time.Time{}
	if noCharge {
		o.Payment = PayNone
		e.m.payment("refund", "no_charge")
		o.Version++
		e.logf(o.ID, "nothing to refund")
		e.changed(o, now)
		return
	}
	o.Payment, o.RefundID = PayRefunded, refundID
	_ = o.move(Refunded, now, "refund "+refundID)
	e.m.payment("refund", "refunded")
	e.m.transition(Refunded)
	e.logf(o.ID, "order refunded", "refund_id", refundID)
	e.Outbox.Append(o.ID, "order.refunded", now, map[string]string{"refund_id": refundID})
	e.changed(o, now)
}

// checkRidersLocked handles silent riders: before pickup the order goes
// back to dispatch, after pickup it is refunded after
// RiderSilentAfterPickup; silent free riders go offline.
func (e *Engine) checkRidersLocked(now time.Time, ids []string) {
	idleCheck := now.Sub(e.lastIdleCheck) >= time.Minute
	if idleCheck {
		e.lastIdleCheck = now
		e.Riders.ResetLoad() // the load counters cover the last minute
	}
	for _, rid := range sortedKeys(e.riders) {
		rd := e.riders[rid]
		if len(rd.Orders) == 0 && !idleCheck {
			continue
		}
		pos, ok := e.Riders.Get(rid)
		silent := time.Duration(math.MaxInt64)
		if ok {
			silent = now.Sub(pos.At)
		}
		if !e.graceFrom.IsZero() {
			silent = min(silent, now.Sub(e.graceFrom)) // no ping could arrive during an outage
		}
		if len(rd.Orders) == 0 {
			if ok && silent >= e.cfg.RiderIdleOffline {
				e.Riders.Remove(rid)
			}
			continue
		}
		for _, oid := range append([]string(nil), rd.Orders...) {
			o := e.orders[oid]
			switch {
			case o.State != PickedUp && silent >= e.cfg.RiderSilentBeforePickup:
				e.releaseRider(rid, oid, now)
				o.RiderID, o.BundleWith = "", ""
				o.eligibleAt, o.dispatchAfter, o.pooledAt = now, now, time.Time{}
				o.Version++
				e.stats.RiderReassigned++
				e.Outbox.Append(oid, "order.rider_reassigned", now, map[string]string{"from_rider": rid})
				e.logf(oid, "rider silent before pickup: reassigning", "rider_id", rid)
				e.changed(o, now)
			case o.State == PickedUp && silent >= e.cfg.RiderSilentAfterPickup:
				e.stats.RiderLost++
				e.cancelLocked(o, now, "rider_lost")
			}
		}
		if len(rd.Orders) == 0 && ok {
			e.Riders.Remove(rid)
		}
	}
}

// dispatchLocked runs one dispatch round.
func (e *Engine) dispatchLocked(now time.Time) {
	var in []JobInput
	var waitingSince []time.Time
	d := e.cfg.Dispatch
	for _, id := range e.activeIDs() {
		o := e.orders[id]
		if o.RiderID != "" || now.Before(o.dispatchAfter) {
			continue
		}
		if o.State != Accepted && o.State != Preparing && o.State != Ready {
			continue
		}
		r, _ := e.cat.ref(o.RestaurantID)
		ready := o.ExpectReady
		if o.State == Ready {
			ready = o.readyAt
		}
		// batched: an order far from ready cannot get a rider without idling
		// too long, so it waits outside the batch (just in time)
		if d.HorizonMin > 0 && ready.Sub(now).Minutes() > d.HorizonMin {
			continue
		}
		if o.pooledAt.IsZero() {
			o.pooledAt = now
		}
		in = append(in, JobInput{OrderID: id, RestaurantID: o.RestaurantID, Pick: r.Loc, Drop: o.Drop, ReadyAt: ready})
		waitingSince = append(waitingSince, o.pooledAt)
	}
	if len(in) == 0 {
		return
	}
	if d.MaxJobs <= 0 || len(in) <= d.MaxJobs {
		e.assignBatchLocked(now, in)
		return
	}
	// More orders than one matrix may hold: solve them in batches, the orders
	// that have waited longest first. Every order is looked at in every round;
	// keeping only the first batch would let orders that no rider can reach
	// block all the others.
	idx := make([]int, len(in))
	for i := range idx {
		idx[i] = i
	}
	sort.SliceStable(idx, func(a, b int) bool { return waitingSince[idx[a]].Before(waitingSince[idx[b]]) })
	for len(idx) > 0 {
		n := min(d.MaxJobs, len(idx))
		batch := make([]JobInput, 0, n)
		for _, i := range idx[:n] {
			batch = append(batch, in[i])
		}
		e.assignBatchLocked(now, batch)
		idx = idx[n:]
	}
}

// assignBatchLocked matches one batch of orders with the riders still free.
func (e *Engine) assignBatchLocked(now time.Time, in []JobInput) {
	d := e.cfg.Dispatch
	jobs := d.Stack(in)
	// free riders with a fresh position within pickup range of some job
	picks := map[string][]Point{} // cell -> distinct pickup points
	for _, j := range jobs {
		c := Cell(j.Pick)
		if len(picks[c]) == 0 || picks[c][len(picks[c])-1] != j.Pick {
			picks[c] = append(picks[c], j.Pick)
		}
	}
	var points []Point
	for _, c := range sortedKeys(picks) {
		points = append(points, picks[c]...)
	}
	var free []FreeRider
	for _, id := range sortedKeys(e.riders) {
		if len(e.riders[id].Orders) > 0 {
			continue
		}
		p, ok := e.Riders.Get(id)
		if !ok || now.Sub(p.At) >= e.cfg.RiderSilentBeforePickup {
			continue // offline, or silent so long that the order would come straight back
		}
		for _, pt := range points {
			if DistanceKm(p.Loc, pt) <= d.MaxPickupKm {
				free = append(free, FreeRider{ID: id, Loc: p.Loc})
				break
			}
		}
	}
	for _, a := range d.Assign(jobs, free, now) {
		rd := e.riders[a.Rider]
		rd.Orders = append([]string(nil), a.Job.Orders...)
		rd.busySince = now
		kind := "solo"
		if len(a.Job.Orders) > 1 {
			kind = "stacked"
			e.stats.StackedJobs++
		}
		e.stats.Assignments++
		e.m.assignment(kind)
		for i, oid := range a.Job.Orders {
			o := e.orders[oid]
			o.RiderID = a.Rider
			o.Version++
			if len(a.Job.Orders) > 1 {
				o.BundleWith = a.Job.Orders[1-i]
			}
			// waited since it became dispatchable: acceptance, or for batched
			// dispatch the start of its horizon before the expected ready time
			start := o.eligibleAt
			if h := d.HorizonMin; h > 0 {
				if t := o.ExpectReady.Add(-time.Duration(h * float64(time.Minute))); t.After(start) {
					start = t
				}
			}
			lat := math.Max(0, now.Sub(start).Seconds())
			e.stats.AssignLatencySec = append(e.stats.AssignLatencySec, lat)
			e.stats.AssignSinceAcceptSec = append(e.stats.AssignSinceAcceptSec, now.Sub(o.eligibleAt).Seconds())
			e.m.assignLatency(lat)
			e.logf(oid, "rider assigned", "rider_id", a.Rider, "kind", kind)
			e.Outbox.Append(oid, "order.rider_assigned", now, map[string]string{"rider_id": a.Rider, "kind": kind})
			e.changed(o, now)
		}
	}
}

// surgeLocked returns the surge multiplier near a restaurant, recomputed
// at most every 30 s per cell (production computes surge per cell on a
// schedule, not per request).
func (e *Engine) surgeLocked(p Point) float64 {
	cell := Cell(p)
	now := e.clock.Now()
	if c, ok := e.surge[cell]; ok && now.Sub(c.at) < 30*time.Second {
		return c.val
	}
	v := e.computeSurgeLocked(p)
	e.surge[cell] = surgeEntry{val: v, at: now}
	return v
}

type surgeEntry struct {
	val float64
	at  time.Time
}

func (e *Engine) computeSurgeLocked(p Point) float64 {
	demand := 0
	for id := range e.active {
		o := e.orders[id]
		if o.RiderID != "" || (o.State != Accepted && o.State != Preparing && o.State != Ready) {
			continue
		}
		if r, ok := e.cat.ref(o.RestaurantID); ok && DistanceKm(r.Loc, p) <= e.cfg.SurgeRadiusKm {
			demand++
		}
	}
	if demand == 0 {
		return 1
	}
	near, _ := e.Riders.Nearby(p, e.cfg.SurgeRadiusKm)
	supply := 0
	for _, rp := range near {
		if rd := e.riders[rp.ID]; rd != nil && len(rd.Orders) == 0 {
			supply++
		}
	}
	return SurgeFor(demand, supply)
}

// ---------------------------------------------------------------------------
// reads for metrics, simulations and checks
// ---------------------------------------------------------------------------

// Stats returns a copy of the engine statistics.
func (e *Engine) Stats() EngineStats {
	e.mu.Lock()
	defer e.mu.Unlock()
	s := e.stats
	s.AssignLatencySec = append([]float64(nil), e.stats.AssignLatencySec...)
	s.AssignSinceAcceptSec = append([]float64(nil), e.stats.AssignSinceAcceptSec...)
	s.DeliveryMin = append([]float64(nil), e.stats.DeliveryMin...)
	s.FoodWaitMin = append([]float64(nil), e.stats.FoodWaitMin...)
	s.PlacedPerMinute = map[int]int{}
	for k, v := range e.stats.PlacedPerMinute {
		s.PlacedPerMinute[k] = v
	}
	return s
}

// Orders returns every order, sorted by id.
func (e *Engine) Orders() []Order {
	e.mu.Lock()
	defer e.mu.Unlock()
	out := make([]Order, 0, len(e.orders))
	for _, id := range sortedKeys(e.orders) {
		out = append(out, e.orders[id].copy())
	}
	return out
}

// InFlight counts non-terminal orders per state.
func (e *Engine) InFlight() map[State]int {
	e.mu.Lock()
	defer e.mu.Unlock()
	out := map[State]int{}
	for id := range e.active {
		out[e.orders[id].State]++
	}
	return out
}

// OrdersLastMinute counts orders placed in the last 60 s.
func (e *Engine) OrdersLastMinute() int {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.placedAt = e.lastMinuteLocked(e.clock.Now())
	return len(e.placedAt)
}

// lastMinuteLocked returns the placement times of the last 60 s.
func (e *Engine) lastMinuteLocked(now time.Time) []time.Time {
	i := sort.Search(len(e.placedAt), func(i int) bool { return now.Sub(e.placedAt[i]) < time.Minute })
	return e.placedAt[i:]
}

// RiderCounts returns online riders (in the index) and busy riders.
func (e *Engine) RiderCounts() (online, busy int) {
	e.mu.Lock()
	defer e.mu.Unlock()
	for id, rd := range e.riders {
		if _, ok := e.Riders.Get(id); ok || len(rd.Orders) > 0 {
			online++
			if len(rd.Orders) > 0 {
				busy++
			}
		}
	}
	return
}

// RiderBusy returns the total busy time of every rider (closing open spans at now).
func (e *Engine) RiderBusy(now time.Time) map[string]time.Duration {
	e.mu.Lock()
	defer e.mu.Unlock()
	out := map[string]time.Duration{}
	for id, rd := range e.riders {
		b := rd.BusyTotal
		if !rd.busySince.IsZero() {
			b += now.Sub(rd.busySince)
		}
		out[id] = b
	}
	return out
}

// ResetRiderIndex forgets every position (a regional failover: positions
// are not replicated, riders re-announce themselves within one ping).
func (e *Engine) ResetRiderIndex() {
	e.mu.Lock()
	defer e.mu.Unlock()
	e.Riders.Clear()
	e.graceFrom = e.clock.Now()
}

// AfterOutage restarts the timers that wait for somebody outside: while the
// city could not be reached, no rider could ping and no tablet could accept.
// Without it the first tick would take every rider for silent and reject every
// paid order whose three minutes ran out during the outage.
func (e *Engine) AfterOutage() {
	e.mu.Lock()
	defer e.mu.Unlock()
	now := e.clock.Now()
	e.graceFrom = now
	for id := range e.active {
		if o := e.orders[id]; o.State == Placed && o.Payment == PayCaptured {
			o.acceptDeadline = now.Add(e.cfg.AcceptTimeout)
		}
	}
}
