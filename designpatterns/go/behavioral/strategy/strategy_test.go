// Unit tests for strategy.go in the strategy package.
//
// Author: Animesh Kumar Dubey

package strategy_test

import (
	"errors"
	"math"
	"testing"

	"tutorials/designpatterns/behavioral/strategy"
)

func mustPercentage(t *testing.T, p int) strategy.Percentage {
	t.Helper()
	s, err := strategy.NewPercentage(p)
	if err != nil {
		t.Fatal(err)
	}
	return s
}

func TestRegular(t *testing.T) {
	if got := (strategy.Regular{}).Total(1999, 3); got != 5997 {
		t.Fatalf("got %d", got)
	}
}

func TestPercentageRoundsHalfUp(t *testing.T) {
	cases := []struct{ percent, unit, qty, want int }{
		{10, 1999, 3, 5397}, // 5397.3 -> 5397
		{15, 333, 1, 283},   // 283.05 -> 283
		{50, 1, 1, 1},       // 0.5 -> 1 (half rounds up)
		{50, 3, 1, 2},       // 1.5 -> 2
		{0, 500, 1, 500},
		{100, 500, 2, 0},
	}
	for _, c := range cases {
		if got := mustPercentage(t, c.percent).Total(c.unit, c.qty); got != c.want {
			t.Errorf("%d%% of %dx%d = %d, want %d", c.percent, c.unit, c.qty, got, c.want)
		}
	}
}

func TestBulkThresholdIsInclusive(t *testing.T) {
	b, _ := strategy.NewBulk(10, 100)
	if got := b.Total(1000, 9); got != 9000 {
		t.Fatalf("below threshold = %d", got)
	}
	if got := b.Total(1000, 10); got != 9000 {
		t.Fatalf("at threshold = %d", got)
	}
	big, _ := strategy.NewBulk(1, 5000)
	if got := big.Total(1000, 3); got != 0 {
		t.Fatalf("discount larger than price must clamp to 0, got %d", got)
	}
}

func TestInvalidParams(t *testing.T) {
	for _, p := range []int{-1, 101} {
		if _, err := strategy.NewPercentage(p); !errors.Is(err, strategy.ErrInvalidParam) {
			t.Errorf("percent %d: err = %v", p, err)
		}
	}
	if _, err := strategy.NewBulk(0, 1); !errors.Is(err, strategy.ErrInvalidParam) {
		t.Errorf("threshold 0: err = %v", err)
	}
	if _, err := strategy.FromConfig("percentage", nil); !errors.Is(err, strategy.ErrInvalidParam) {
		t.Errorf("missing percent: err = %v", err)
	}
	if _, err := strategy.FromConfig("bogo", nil); !errors.Is(err, strategy.ErrUnknownStrategy) {
		t.Errorf("unknown: err = %v", err)
	}
}

func TestCheckoutSwapsStrategy(t *testing.T) {
	c := strategy.NewCheckout(nil)
	if c.Strategy().Name() != "regular" {
		t.Fatalf("default = %s", c.Strategy().Name())
	}
	if got, _ := c.Quote(1000, 10); got != 10000 {
		t.Fatalf("regular = %d", got)
	}
	bulk, err := strategy.FromConfig("bulk", map[string]int{"threshold": 10, "discount_cents": 100})
	if err != nil {
		t.Fatal(err)
	}
	c.SetStrategy(bulk)
	if got, _ := c.Quote(1000, 10); got != 9000 {
		t.Fatalf("bulk = %d", got)
	}
	if _, err := c.Quote(-1, 1); !errors.Is(err, strategy.ErrNegativeInput) {
		t.Fatalf("negative: err = %v", err)
	}
}

func TestSetStrategyNilMeansRegularLikeNewCheckout(t *testing.T) {
	c := strategy.NewCheckout(mustPercentage(t, 10))
	c.SetStrategy(nil)
	if got, err := c.Quote(1000, 2); err != nil || got != 2000 {
		t.Fatalf("got %d, %v", got, err)
	}
}

func TestTotalThatDoesNotFitIsAnErrorNotAWrongPrice(t *testing.T) {
	c := strategy.NewCheckout(nil)
	if got, err := c.Quote(math.MaxInt/2, 3); !errors.Is(err, strategy.ErrTotalTooLarge) {
		t.Fatalf("got %d, %v", got, err)
	}
	c.SetStrategy(mustPercentage(t, 10))
	if got, err := c.Quote(math.MaxInt/2, 1); !errors.Is(err, strategy.ErrTotalTooLarge) {
		t.Fatalf("got %d, %v", got, err)
	}
	if got, err := c.Quote(math.MaxInt/1000, 0); err != nil || got != 0 {
		t.Fatalf("nothing ordered: got %d, %v", got, err)
	}
}
