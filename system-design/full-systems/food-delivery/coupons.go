// Coupons with usage limits: "WELCOME50, 50% off up to Rs 100, first 1,000
// orders, once per customer". The limit is a promise with money attached, so
// redemption is atomic: the total count, the per-customer count and the
// redemption record change together under one lock (in SQL, a conditional
// UPDATE ... WHERE used < limit plus a unique key on (code, customer) for
// once-per-customer coupons, in one transaction).
//
// A redemption belongs to an order. Cancelling the order (customer cancel,
// restaurant reject, payment failure) releases it, so a cancelled order does
// not burn a customer's one use. Redeem is idempotent per order id.
//
// NaiveCoupons is the check-then-act version kept for the race example: two
// orders read used=999, both pass the check, both write 1000, and 1,001
// redemptions exist for a limit of 1,000.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"errors"
	"sync"
)

// Coupon errors.
var (
	ErrCouponUnknown   = errors.New("unknown coupon")
	ErrCouponExhausted = errors.New("coupon usage limit reached")
	ErrCouponUsed      = errors.New("coupon already used by this customer")
	ErrCouponMinOrder  = errors.New("order total is below the coupon minimum")
)

// Coupon is a percentage discount with a cap and usage limits.
type Coupon struct {
	Code        string `json:"code"`
	PercentOff  int    `json:"percent_off"`
	MaxDiscount Money  `json:"max_discount_paise"`
	MinOrder    Money  `json:"min_order_paise"`
	TotalLimit  int    `json:"total_limit"`
	PerCustomer int    `json:"per_customer_limit"`
}

// Discount returns the discount on a food subtotal (0 if below the minimum).
func (c Coupon) Discount(subtotal Money) (Money, error) {
	if subtotal < c.MinOrder {
		return 0, ErrCouponMinOrder
	}
	d := subtotal * Money(c.PercentOff) / 100
	if d > c.MaxDiscount {
		d = c.MaxDiscount
	}
	return d, nil
}

type redemption struct {
	code, customer string
	active         bool
}

// Coupons stores coupons and redemptions.
type Coupons struct {
	mu          sync.Mutex
	coupons     map[string]Coupon
	used        map[string]int            // code -> active redemptions
	perCustomer map[string]map[string]int // code -> customer -> active
	byOrder     map[string]*redemption
}

// NewCoupons creates an empty coupon store.
func NewCoupons() *Coupons {
	return &Coupons{coupons: map[string]Coupon{}, used: map[string]int{}, perCustomer: map[string]map[string]int{},
		byOrder: map[string]*redemption{}}
}

// Add registers a coupon.
func (s *Coupons) Add(c Coupon) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.coupons[c.Code] = c
	if s.perCustomer[c.Code] == nil {
		s.perCustomer[c.Code] = map[string]int{}
	}
}

// Get returns a coupon by code.
func (s *Coupons) Get(code string) (Coupon, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	c, ok := s.coupons[code]
	return c, ok
}

// Check says whether customer could redeem code now, without redeeming it. A
// quote shows the answer; only Redeem decides.
func (s *Coupons) Check(code, customer string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.checkLocked(code, customer)
}

func (s *Coupons) checkLocked(code, customer string) error {
	c, ok := s.coupons[code]
	if !ok {
		return ErrCouponUnknown
	}
	if s.used[code] >= c.TotalLimit {
		return ErrCouponExhausted
	}
	if c.PerCustomer > 0 && s.perCustomer[code][customer] >= c.PerCustomer {
		return ErrCouponUsed
	}
	return nil
}

// Redeem atomically checks both limits and records the redemption for an
// order. Calling it again for the same order returns nil (idempotent).
func (s *Coupons) Redeem(code, customer, orderID string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if r, ok := s.byOrder[orderID]; ok && r.active {
		return nil
	}
	if err := s.checkLocked(code, customer); err != nil {
		return err
	}
	s.used[code]++
	s.perCustomer[code][customer]++
	s.byOrder[orderID] = &redemption{code: code, customer: customer, active: true}
	return nil
}

// Release undoes an order's redemption (compensation). Idempotent.
func (s *Coupons) Release(orderID string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	r, ok := s.byOrder[orderID]
	if !ok || !r.active {
		return
	}
	r.active = false
	s.used[r.code]--
	if s.perCustomer[r.code][r.customer]--; s.perCustomer[r.code][r.customer] <= 0 {
		delete(s.perCustomer[r.code], r.customer)
	}
}

// Used returns active redemptions of a code.
func (s *Coupons) Used(code string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.used[code]
}

// ActiveRedemptions counts redemption records that are active for a code
// (must always equal Used).
func (s *Coupons) ActiveRedemptions(code string) int {
	s.mu.Lock()
	defer s.mu.Unlock()
	n := 0
	for _, r := range s.byOrder {
		if r.code == code && r.active {
			n++
		}
	}
	return n
}

// NaiveCoupons is the buggy check-then-act store.
type NaiveCoupons struct {
	mu          sync.Mutex
	Limit       int
	used        int
	Redemptions int
}

// Check reads the counter and decides (step 1 of the race).
func (n *NaiveCoupons) Check() (used int, ok bool) {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.used, n.used < n.Limit
}

// Commit writes seen+1 and records a redemption (step 2 of the race).
func (n *NaiveCoupons) Commit(seen int) {
	n.mu.Lock()
	defer n.mu.Unlock()
	n.used = seen + 1
	n.Redemptions++
}

// Counter returns the stored counter.
func (n *NaiveCoupons) Counter() int {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.used
}
