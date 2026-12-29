// Geo helpers: geohash cells (the partition and index key for restaurants
// and riders), great-circle distance, the cells that cover a radius, and the
// travel-time model used by ETA prediction and dispatch.
//
// A geohash interleaves longitude and latitude bits and writes them in base
// 32, so nearby points share a prefix. At precision 6 a cell is about
// 1.2 km x 0.6 km, the size used here for the rider index and the
// restaurant index. H3 (hexagons) gives every neighbour the same distance,
// which is nicer for surge and supply maps; geohash is used here because it
// is 40 lines of standard library code.
//
// Author: Animesh Kumar Dubey

package delivery

import (
	"math"
	"sort"
)

const geohashAlphabet = "0123456789bcdefghjkmnpqrstuvwxyz"

// CellPrecision is the geohash length of an index cell.
const CellPrecision = 6

// Point is a latitude and longitude in degrees.
type Point struct {
	Lat float64 `json:"lat"`
	Lng float64 `json:"lng"`
}

// Geohash encodes a point with the given number of base-32 characters.
func Geohash(lat, lng float64, precision int) string {
	latLo, latHi := -90.0, 90.0
	lngLo, lngHi := -180.0, 180.0
	out := make([]byte, 0, precision)
	bit, ch, even := 0, 0, true
	for len(out) < precision {
		if even {
			mid := (lngLo + lngHi) / 2
			if lng >= mid {
				ch = ch<<1 | 1
				lngLo = mid
			} else {
				ch <<= 1
				lngHi = mid
			}
		} else {
			mid := (latLo + latHi) / 2
			if lat >= mid {
				ch = ch<<1 | 1
				latLo = mid
			} else {
				ch <<= 1
				latHi = mid
			}
		}
		even = !even
		bit++
		if bit == 5 {
			out = append(out, geohashAlphabet[ch])
			bit, ch = 0, 0
		}
	}
	return string(out)
}

// Cell returns the index cell of a point.
func Cell(p Point) string { return Geohash(p.Lat, p.Lng, CellPrecision) }

// cellSize returns the height and width in degrees of a geohash cell.
func cellSize(precision int) (dLat, dLng float64) {
	bits := precision * 5
	lngBits := (bits + 1) / 2
	latBits := bits / 2
	return 180 / math.Pow(2, float64(latBits)), 360 / math.Pow(2, float64(lngBits))
}

// minLngCos is the cosine of 85 degrees of latitude, see CellsWithin.
const minLngCos = 0.0872

// Valid reports whether p is a place on Earth: latitude -90 to 90, longitude
// -180 to 180. NaN fails both comparisons, so it is refused too.
func (p Point) Valid() bool {
	return p.Lat >= -90 && p.Lat <= 90 && p.Lng >= -180 && p.Lng <= 180
}

// CellsWithin returns the sorted cells that cover a circle of radiusKm
// around p (the cells of its bounding box). Callers filter candidates by
// exact distance afterwards. A degree of longitude shrinks to nothing at the
// poles, so without a limit one search at latitude 90 would list billions of
// cells; beyond 85 degrees, where nobody delivers food, the box keeps the
// width it has at 85 and no longer covers the whole circle.
func CellsWithin(p Point, radiusKm float64) []string {
	dLat, dLng := cellSize(CellPrecision)
	latSpan := radiusKm / 111.0
	lngSpan := radiusKm / (111.0 * math.Max(minLngCos, math.Cos(p.Lat*math.Pi/180)))
	seen := map[string]bool{}
	// Sample points no further apart than one cell, plus the far edges, so
	// every cell of the box is hit at least once.
	step := func(lo, hi, d float64) []float64 {
		var out []float64
		for v := lo; v < hi; v += d * 0.999 {
			out = append(out, v)
		}
		return append(out, hi)
	}
	for _, lat := range step(p.Lat-latSpan, p.Lat+latSpan, dLat) {
		for _, lng := range step(p.Lng-lngSpan, p.Lng+lngSpan, dLng) {
			seen[Geohash(lat, lng, CellPrecision)] = true
		}
	}
	out := make([]string, 0, len(seen))
	for c := range seen {
		out = append(out, c)
	}
	sort.Strings(out)
	return out
}

// DistanceKm is the great-circle (haversine) distance between two points.
func DistanceKm(a, b Point) float64 {
	const r = 6371.0
	la1, la2 := a.Lat*math.Pi/180, b.Lat*math.Pi/180
	dla := la2 - la1
	dlo := (b.Lng - a.Lng) * math.Pi / 180
	h := math.Sin(dla/2)*math.Sin(dla/2) + math.Cos(la1)*math.Cos(la2)*math.Sin(dlo/2)*math.Sin(dlo/2)
	return 2 * r * math.Asin(math.Min(1, math.Sqrt(h)))
}

// Offset moves a point by north and east kilometres.
func Offset(p Point, northKm, eastKm float64) Point {
	return Point{Lat: p.Lat + northKm/111.0, Lng: p.Lng + eastKm/(111.0*math.Cos(p.Lat*math.Pi/180))}
}

// Travel model: road distance is about 1.3x the straight line in a dense
// city, and a two-wheeler averages about 20 km/h at dinner time.
const (
	RoadFactor = 1.3
	RiderKmh   = 20.0
)

// TravelMinutes estimates riding time between two points.
func TravelMinutes(a, b Point) float64 {
	return DistanceKm(a, b) * RoadFactor / RiderKmh * 60
}

// MoveTowards moves from a towards b by at most km along the straight line
// and reports whether b was reached.
func MoveTowards(a, b Point, km float64) (Point, bool) {
	d := DistanceKm(a, b)
	if d <= km || d == 0 {
		return b, true
	}
	f := km / d
	return Point{Lat: a.Lat + (b.Lat-a.Lat)*f, Lng: a.Lng + (b.Lng-a.Lng)*f}, false
}

func round2(v float64) float64 { return math.Round(v*100) / 100 }
func round1(v float64) float64 { return math.Round(v*10) / 10 }
