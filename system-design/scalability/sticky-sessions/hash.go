// Hashing, a seeded random source and load statistics shared by the
// affinity methods, the simulation and the worked examples.
//
// Everything here is deterministic: the same input gives the same output
// on every machine and Go version, which keeps the golden files stable.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"math"
	"sort"
)

// Hash64 hashes a string with 64-bit FNV-1a followed by the splitmix64
// finaliser. FNV-1a alone mixes short, similar keys (user-1, user-2) poorly
// in the high bits; the finaliser spreads every input bit over the whole
// word, which matters for modulo and for positions on a ring.
func Hash64(s string) uint64 {
	h := uint64(14695981039346656037)
	for i := 0; i < len(s); i++ {
		h ^= uint64(s[i])
		h *= 1099511628211
	}
	return mix64(h)
}

func mix64(z uint64) uint64 {
	z ^= z >> 30
	z *= 0xbf58476d1ce4e5b9
	z ^= z >> 27
	z *= 0x94d049bb133111eb
	z ^= z >> 31
	return z
}

// Rand is a small seeded random source (splitmix64). It is used instead of
// math/rand so the sequence is fixed by this file, not by the Go release.
// It is not safe for concurrent use.
type Rand struct{ state uint64 }

// NewRand returns a source seeded with seed.
func NewRand(seed uint64) *Rand { return &Rand{state: seed} }

// Uint64 returns the next 64 random bits.
func (r *Rand) Uint64() uint64 {
	r.state += 0x9e3779b97f4a7c15
	return mix64(r.state)
}

// Float64 returns a number in [0, 1).
func (r *Rand) Float64() float64 { return float64(r.Uint64()>>11) / (1 << 53) }

// Intn returns a number in [0, n).
func (r *Rand) Intn(n int) int { return int(r.Uint64() % uint64(n)) }

// ExpFloat64 returns an exponentially distributed number with mean 1, for
// Poisson arrivals.
func (r *Rand) ExpFloat64() float64 { return -math.Log(1 - r.Float64()) }

// Zipf draws ranks 0..n-1 with probability proportional to 1/(rank+1)^s:
// a few heavy users and a long tail of light ones, as real traffic is.
type Zipf struct {
	cdf []float64
}

// NewZipf precomputes the cumulative distribution.
func NewZipf(n int, s float64) *Zipf {
	cdf := make([]float64, n)
	total := 0.0
	for i := 0; i < n; i++ {
		total += 1 / math.Pow(float64(i+1), s)
		cdf[i] = total
	}
	for i := range cdf {
		cdf[i] /= total
	}
	return &Zipf{cdf: cdf}
}

// Weight returns the probability of rank i.
func (z *Zipf) Weight(i int) float64 {
	if i == 0 {
		return z.cdf[0]
	}
	return z.cdf[i] - z.cdf[i-1]
}

// Draw returns a rank.
func (z *Zipf) Draw(r *Rand) int {
	u := r.Float64()
	i := sort.SearchFloat64s(z.cdf, u)
	if i >= len(z.cdf) {
		i = len(z.cdf) - 1
	}
	return i
}

// LoadStats summarises how evenly a load is spread over backends.
type LoadStats struct {
	// CV is the coefficient of variation: standard deviation / mean. 0 is a
	// perfect spread; 0.5 means a typical backend is 50% off the mean.
	CV float64 `json:"cv"`
	// MaxOverAvg is the busiest backend's load divided by the mean: the
	// number capacity has to be planned for.
	MaxOverAvg float64 `json:"max_over_avg"`
	// MinOverAvg is the idlest backend's load divided by the mean.
	MinOverAvg float64 `json:"min_over_avg"`
}

// Spread computes LoadStats over per-backend loads (population standard
// deviation). Empty or all-zero input gives zeros.
func Spread(loads []float64) LoadStats {
	if len(loads) == 0 {
		return LoadStats{}
	}
	sum, mx, mn := 0.0, loads[0], loads[0]
	for _, v := range loads {
		sum += v
		mx = math.Max(mx, v)
		mn = math.Min(mn, v)
	}
	mean := sum / float64(len(loads))
	if mean == 0 {
		return LoadStats{}
	}
	ss := 0.0
	for _, v := range loads {
		ss += (v - mean) * (v - mean)
	}
	return LoadStats{
		CV:         Round(math.Sqrt(ss/float64(len(loads)))/mean, 3),
		MaxOverAvg: Round(mx/mean, 3),
		MinOverAvg: Round(mn/mean, 3),
	}
}

// Round rounds v to the given number of decimals (half away from zero).
func Round(v float64, decimals int) float64 {
	p := math.Pow(10, float64(decimals))
	return math.Round(v*p) / p
}
