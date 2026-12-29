// Unit tests for geohash cells, distances, serviceability search and
// pricing.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"math"
	"math/rand/v2"
	"testing"
	"time"
)

var koramangala = Point{Lat: 12.9352, Lng: 77.6245}

func TestGeohashKnownValueAndPrefixes(t *testing.T) {
	if got := Cell(koramangala); got != "tdr1w6" {
		t.Fatalf("cell %q", got)
	}
	if Geohash(koramangala.Lat, koramangala.Lng, 5) != "tdr1w" {
		t.Fatal("a shorter geohash is a prefix of the longer one")
	}
}

func TestDistanceAndOffset(t *testing.T) {
	mumbai := Point{Lat: 19.076, Lng: 72.8777}
	bengaluru := Point{Lat: 12.9716, Lng: 77.5946}
	if d := DistanceKm(bengaluru, mumbai); d < 830 || d > 860 {
		t.Fatalf("Bengaluru to Mumbai %v km", d)
	}
	p := Offset(koramangala, 3, 4)
	if d := DistanceKm(koramangala, p); math.Abs(d-5) > 0.05 {
		t.Fatalf("offset 3 north 4 east should be 5 km, got %v", d)
	}
	if m := TravelMinutes(koramangala, p); math.Abs(m-5*RoadFactor/RiderKmh*60) > 0.2 {
		t.Fatalf("travel %v min", m)
	}
}

func TestCellsWithinCoversEveryPointInTheRadius(t *testing.T) {
	rng := rand.New(rand.NewPCG(1, 2))
	for _, radius := range []float64{0.5, 3, 8} {
		set := map[string]bool{}
		for _, c := range CellsWithin(koramangala, radius) {
			set[c] = true
		}
		for i := 0; i < 2000; i++ {
			ang, r := rng.Float64()*2*math.Pi, radius*math.Sqrt(rng.Float64())
			p := Offset(koramangala, r*math.Cos(ang), r*math.Sin(ang))
			if !set[Cell(p)] {
				t.Fatalf("radius %v: point %v (cell %s) not covered", radius, p, Cell(p))
			}
		}
	}
}

func testRestaurant() Restaurant {
	return Restaurant{ID: "blr-r1", Name: "Spice Route Biryani", City: "Bengaluru", Loc: Offset(koramangala, 0.5, 0.3),
		Cuisines: []string{"biryani"}, OpenMin: 660, CloseMin: 1410, RadiusKm: 5, PrepMin: 15, Rating: 4.4,
		Menu: []MenuItem{{ID: "i01", Name: "Chicken Dum Biryani", Price: 32900}, {ID: "i02", Name: "Raita", Price: 4900}}}
}

func TestOpenHoursWrapPastMidnight(t *testing.T) {
	r := Restaurant{OpenMin: 18 * 60, CloseMin: 26 * 60} // 18:00 to 02:00
	at := func(hh, mm int) time.Time { return time.Date(2026, 1, 1, hh, mm, 0, 0, IST) }
	for _, c := range []struct {
		hh, mm int
		open   bool
	}{{17, 59, false}, {18, 0, true}, {23, 30, true}, {1, 30, true}, {2, 0, false}, {12, 0, false}} {
		if r.OpenAt(at(c.hh, c.mm)) != c.open {
			t.Errorf("%02d:%02d open=%v", c.hh, c.mm, !c.open)
		}
	}
}

func TestSearchFiltersRadiusHoursAndWords(t *testing.T) {
	cat := NewCatalogue(8)
	r := testRestaurant()
	cat.Add(r)
	far := testRestaurant()
	far.ID, far.Loc = "blr-r2", Offset(koramangala, 6, 0) // 6 km, radius 5
	cat.Add(far)
	closed := testRestaurant()
	closed.ID, closed.OpenMin, closed.CloseMin = "blr-r3", 420, 960
	cat.Add(closed)
	res, st := cat.Search("Bengaluru", koramangala, "dum biryani", Epoch, 10, NewETAModel(false))
	if len(res) != 1 || res[0].ID != "blr-r1" || st.OutOfRadius != 1 || st.Closed != 1 {
		t.Fatalf("results %+v stats %+v", res, st)
	}
	if none, _ := cat.Search("Bengaluru", koramangala, "pizza", Epoch, 10, nil); len(none) != 0 {
		t.Fatal("no restaurant serves pizza")
	}
	if other, _ := cat.Search("Mumbai", koramangala, "", Epoch, 10, nil); len(other) != 0 {
		t.Fatal("search is per city")
	}
}

func TestDeliveryFeeAndSurge(t *testing.T) {
	for _, c := range []struct {
		km    float64
		surge float64
		want  Money
	}{{1, 1, 2500}, {3, 1, 2500}, {3.01, 1, 3300}, {4.6, 1, 4100}, {4.6, 1.5, 6150}} {
		if got := DeliveryFee(c.km, c.surge); got != c.want {
			t.Errorf("fee(%v km, %v) = %d, want %d", c.km, c.surge, got, c.want)
		}
	}
	if SurgeFor(0, 0) != 1 || SurgeFor(5, 10) != 1 || SurgeFor(20, 10) != 1.3 || SurgeFor(1000, 1) != MaxSurge {
		t.Fatal("surge: none without excess demand, capped at MaxSurge")
	}
}

func TestPriceCartTaxesAndCoupons(t *testing.T) {
	r := testRestaurant()
	q, err := PriceCart(&r, []Line{{ItemID: "i01", Qty: 2}, {ItemID: "i02", Qty: 1}}, koramangala, 1, nil)
	if err != nil {
		t.Fatal(err)
	}
	// 2 x 329 + 49 = 707; packaging 3 x 5; 5% food tax on 722; 25 fee + 18% tax
	if q.Subtotal != 70700 || q.Packaging != 1500 || q.FoodTax != 3610 || q.DeliveryFee != 2500 || q.DeliveryTax != 450 || q.Total != 78760 {
		t.Fatalf("%+v", q)
	}
	c := Coupon{Code: "WELCOME50", PercentOff: 50, MaxDiscount: 10000, MinOrder: 14900}
	qc, _ := PriceCart(&r, []Line{{ItemID: "i01", Qty: 2}}, koramangala, 1, &c)
	if qc.Discount != 10000 || qc.CouponError != "" {
		t.Fatalf("capped discount: %+v", qc)
	}
	small, _ := PriceCart(&r, []Line{{ItemID: "i02", Qty: 1}}, koramangala, 1, &c)
	if small.Discount != 0 || small.CouponError == "" {
		t.Fatal("below the minimum the coupon gives nothing and says why")
	}
	if _, err := PriceCart(&r, []Line{{ItemID: "nope", Qty: 1}}, koramangala, 1, nil); err == nil {
		t.Fatal("unknown item")
	}
	if _, err := PriceCart(&r, []Line{{ItemID: "i01", Qty: 0}}, koramangala, 1, nil); err == nil {
		t.Fatal("zero quantity")
	}
}

func TestAddReplacesARestaurant(t *testing.T) {
	cat := NewCatalogue(8)
	r := testRestaurant()
	cat.Add(r)
	r.Name, r.Cuisines, r.Menu = "Dosa Point", []string{"dosa"}, []MenuItem{{ID: "i01", Name: "Masala Dosa", Price: 9900}}
	cat.Add(r)
	if all, _ := cat.Search("Bengaluru", koramangala, "", Epoch, 10, nil); len(all) != 1 {
		t.Fatalf("listed %d times", len(all))
	}
	if old, _ := cat.Search("Bengaluru", koramangala, "biryani", Epoch, 10, nil); len(old) != 0 {
		t.Fatal("found by a dish it no longer serves")
	}
	if now, _ := cat.Search("Bengaluru", koramangala, "dosa", Epoch, 10, nil); len(now) != 1 {
		t.Fatal("found by its new dish")
	}
}
