// ETA prediction for the customer and its calibration.
//
// Predicted delivery time = acceptance allowance + preparation estimate +
// riding time from the restaurant to the customer + hand-off. The
// preparation estimate is the restaurant's declared time until real
// preparation times arrive; then it is an exponentially weighted moving
// average (EWMA) of them, which follows the kitchen slowing down at 20:00.
// Production systems use a learned model with many more features (time of
// day, items, weather, the kitchen's queue); the EWMA is the smallest
// version that shows why learning from outcomes matters.
//
// Calibration: on every delivery the error (actual minus predicted) is
// recorded. Mean signed error (bias) says whether promises are
// systematically optimistic; mean absolute error and the share within 5
// minutes say how useful they are. Both are SLIs with alerts.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"math"
	"sort"
	"sync"
)

// ETA constants (minutes).
const (
	AcceptAllowanceMin = 1.5 // payment and restaurant acceptance
	HandoffMin         = 2.0 // parking, stairs, hand-over
)

// ETAModel learns preparation times per restaurant.
type ETAModel struct {
	mu      sync.Mutex
	Learn   bool
	Alpha   float64
	prep    map[string]float64
	samples map[string]int
	bias    float64 // learned correction, minutes (EWMA of the remaining error)
}

// NewETAModel creates a model; learn=false always uses declared times.
func NewETAModel(learn bool) *ETAModel {
	return &ETAModel{Learn: learn, Alpha: 0.3, prep: map[string]float64{}, samples: map[string]int{}}
}

// PrepEstimate returns the preparation estimate in minutes.
func (m *ETAModel) PrepEstimate(r *Restaurant) float64 {
	m.mu.Lock()
	defer m.mu.Unlock()
	if v, ok := m.prep[r.ID]; ok && m.Learn {
		return v
	}
	return r.PrepMin
}

// ObservePrep feeds a real preparation time (accepted -> ready).
func (m *ETAModel) ObservePrep(r *Restaurant, minutes float64) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if !m.Learn {
		return
	}
	old, ok := m.prep[r.ID]
	if !ok {
		old = r.PrepMin
	}
	m.prep[r.ID] = old + m.Alpha*(minutes-old)
	m.samples[r.ID]++
}

// PredictMinutes is the promised placed -> delivered time in minutes.
func (m *ETAModel) PredictMinutes(r *Restaurant, drop Point) float64 {
	p := AcceptAllowanceMin + m.PrepEstimate(r) + TravelMinutes(r.Loc, drop) + HandoffMin
	m.mu.Lock()
	defer m.mu.Unlock()
	return p + m.bias
}

// RawMinutes is the prediction without the learned bias correction.
func (m *ETAModel) RawMinutes(r *Restaurant, drop Point) float64 {
	return AcceptAllowanceMin + m.PrepEstimate(r) + TravelMinutes(r.Loc, drop) + HandoffMin
}

// ObserveDelivery feeds the outcome of a promise back. The bias correction
// is an EWMA of (actual - raw prediction), the part the formula misses
// (riders slower than the model, food waiting for a rider). It is an
// estimate of the raw error, not an integrator of the corrected error:
// outcomes arrive 35 minutes after the promise, and an integrator with that
// delay overshoots and oscillates.
func (m *ETAModel) ObserveDelivery(raw, actual float64) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.Learn {
		m.bias += 0.02 * ((actual - raw) - m.bias)
	}
}

// Bias returns the learned correction in minutes.
func (m *ETAModel) Bias() float64 {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.bias
}

// Calibration tracks prediction errors.
type Calibration struct {
	mu   sync.Mutex
	errs []float64 // actual - predicted, minutes
	Hist *Histogram
}

// NewCalibration creates a tracker; abs errors also go into hist (seconds),
// which may be nil.
func NewCalibration(hist *Histogram) *Calibration { return &Calibration{Hist: hist} }

// Record adds one delivered order.
func (c *Calibration) Record(predicted, actual float64) {
	c.mu.Lock()
	c.errs = append(c.errs, actual-predicted)
	c.mu.Unlock()
	if c.Hist != nil {
		c.Hist.Observe(math.Abs(actual-predicted) * 60)
	}
}

// CalibrationStats summarises the errors.
type CalibrationStats struct {
	N          int     `json:"deliveries"`
	BiasMin    float64 `json:"bias_minutes"`
	MAEMin     float64 `json:"mean_abs_error_minutes"`
	P50AbsMin  float64 `json:"p50_abs_error_minutes"`
	P90AbsMin  float64 `json:"p90_abs_error_minutes"`
	Within5Pct float64 `json:"within_5_minutes_pct"`
	LatePct    float64 `json:"later_than_promised_pct"`
}

// Stats returns the summary.
func (c *Calibration) Stats() CalibrationStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	var s CalibrationStats
	s.N = len(c.errs)
	if s.N == 0 {
		return s
	}
	abs := make([]float64, 0, s.N)
	sum, sumAbs, within, late := 0.0, 0.0, 0, 0
	for _, e := range c.errs {
		sum += e
		a := math.Abs(e)
		sumAbs += a
		abs = append(abs, a)
		if a <= 5 {
			within++
		}
		if e > 0 {
			late++
		}
	}
	sort.Float64s(abs)
	s.BiasMin = round2(sum / float64(s.N))
	s.MAEMin = round2(sumAbs / float64(s.N))
	s.P50AbsMin = round2(Percentile(abs, 50))
	s.P90AbsMin = round2(Percentile(abs, 90))
	s.Within5Pct = round1(100 * float64(within) / float64(s.N))
	s.LatePct = round1(100 * float64(late) / float64(s.N))
	return s
}
