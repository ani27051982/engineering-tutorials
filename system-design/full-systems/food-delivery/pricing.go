// Cart pricing: food subtotal, packaging, tax, a delivery fee by distance
// with a surge multiplier, and a coupon. Every amount is integer paise and
// every rounding is explicit, so the same cart at the same surge always costs
// the same. Surge is computed again when the order is placed, so the price can
// have gone up since the quote: an order that carries the total the customer
// saw (expected_total_paise) is refused instead of charged more.
//
// Rates are illustrative (5% tax on food, 18% on the delivery fee, Rs 25
// for the first 3 km and Rs 8 per km after that), not any company's
// published prices.
//
// Surge is computed per area from demand (orders waiting for a rider near
// the restaurant) over supply (free riders near it), smoothed into steps of
// 0.1 between 1.0 and 2.0. It pays riders more where they are short and
// nudges some customers to order later, which is the only lever that adds
// riders during a rush.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"math"
)

// Pricing rules.
const (
	FoodTaxPct         = 5
	DeliveryTaxPct     = 18
	PackagingPerItem   = Money(500)  // Rs 5
	BaseDeliveryFee    = Money(2500) // Rs 25 for the first BaseDeliveryKm
	BaseDeliveryKm     = 3.0
	PerKmFee           = Money(800) // Rs 8 per started km after that
	MaxSurge           = 2.0
	SurgeStepPerExcess = 0.25 // +0.25 per unit of demand/supply above 1
)

// QuoteLine is one priced line.
type QuoteLine struct {
	ItemID string `json:"item_id"`
	Name   string `json:"name"`
	Qty    int    `json:"qty"`
	Price  Money  `json:"unit_price_paise"`
	Amount Money  `json:"amount_paise"`
}

// Quote is a priced cart.
type Quote struct {
	RestaurantID string      `json:"restaurant_id"`
	Lines        []QuoteLine `json:"lines"`
	Subtotal     Money       `json:"subtotal_paise"`
	Packaging    Money       `json:"packaging_paise"`
	FoodTax      Money       `json:"food_tax_paise"`
	DistanceKm   float64     `json:"distance_km"`
	Surge        float64     `json:"surge"`
	DeliveryFee  Money       `json:"delivery_fee_paise"`
	DeliveryTax  Money       `json:"delivery_tax_paise"`
	Coupon       string      `json:"coupon,omitempty"`
	CouponError  string      `json:"coupon_error,omitempty"`
	Discount     Money       `json:"discount_paise"`
	Total        Money       `json:"total_paise"`
}

// pct returns amount*p/100 rounded half up.
func pct(amount Money, p int) Money { return (amount*Money(p) + 50) / 100 }

// DeliveryFee returns the fee for a distance and surge.
func DeliveryFee(distanceKm, surge float64) Money {
	fee := BaseDeliveryFee
	if extra := distanceKm - BaseDeliveryKm; extra > 0 {
		fee += PerKmFee * Money(math.Ceil(extra))
	}
	return Money(math.Round(float64(fee) * surge))
}

// SurgeFor turns demand and supply near a restaurant into a multiplier.
func SurgeFor(demand, supply int) float64 {
	if demand == 0 {
		return 1
	}
	ratio := float64(demand) / math.Max(1, float64(supply))
	s := 1 + SurgeStepPerExcess*math.Max(0, ratio-1)
	return math.Min(MaxSurge, math.Round(s*10)/10)
}

// PriceCart prices lines from restaurant r delivered to drop. coupon may be
// nil; a coupon that does not apply is reported in CouponError, not as an
// error, so the customer still sees a price.
func PriceCart(r *Restaurant, lines []Line, drop Point, surge float64, coupon *Coupon) (Quote, error) {
	q := Quote{RestaurantID: r.ID, Surge: surge}
	items := 0
	for _, l := range lines {
		it, ok := r.Item(l.ItemID)
		if !ok || l.Qty < 1 || l.Qty > 20 {
			return Quote{}, ErrBadCart
		}
		amt := it.Price * Money(l.Qty)
		q.Lines = append(q.Lines, QuoteLine{ItemID: it.ID, Name: it.Name, Qty: l.Qty, Price: it.Price, Amount: amt})
		q.Subtotal += amt
		items += l.Qty
	}
	if len(q.Lines) == 0 {
		return Quote{}, ErrBadCart
	}
	q.Packaging = PackagingPerItem * Money(items)
	q.FoodTax = pct(q.Subtotal+q.Packaging, FoodTaxPct)
	q.DistanceKm = round2(DistanceKm(r.Loc, drop))
	q.DeliveryFee = DeliveryFee(q.DistanceKm, surge)
	q.DeliveryTax = pct(q.DeliveryFee, DeliveryTaxPct)
	if coupon != nil {
		q.Coupon = coupon.Code
		d, err := coupon.Discount(q.Subtotal)
		if err != nil {
			q.CouponError = err.Error()
		}
		q.Discount = d
	}
	q.Total = q.Subtotal + q.Packaging + q.FoodTax + q.DeliveryFee + q.DeliveryTax - q.Discount
	return q, nil
}
