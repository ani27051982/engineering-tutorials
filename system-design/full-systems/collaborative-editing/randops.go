// Random documents and operations for the property-style tests, the
// worked examples and the simulations. Everything takes a seeded
// *rand.Rand, so a failing case can be replayed from its seed.
//
// Author: Animesh Kumar Dubey
package collab

import "math/rand"

const alphabet = "abcdefghijklmnopqrstuvwxyz ABCDEFGHIJ"

// RandomText returns n random characters.
func RandomText(rng *rand.Rand, n int) string {
	b := make([]byte, n)
	for i := range b {
		b[i] = alphabet[rng.Intn(len(alphabet))]
	}
	return string(b)
}

// RandomOp returns a random operation on a document of docLen code points:
// a few components, each a retain, an insert of 1 to 3 characters or a
// delete, chosen so the operation covers the whole document.
func RandomOp(rng *rand.Rand, docLen int) Op {
	var op Op
	left := docLen
	for left > 0 || rng.Intn(4) == 0 {
		switch k := rng.Intn(5); {
		case k <= 1 && left > 0:
			n := 1 + rng.Intn(left)
			op.Retain(n)
			left -= n
		case k <= 3:
			op.Insert(RandomText(rng, 1+rng.Intn(3)))
		case left > 0:
			n := 1 + rng.Intn(min(left, 3))
			op.Delete(n)
			left -= n
		}
		if left == 0 && rng.Intn(2) == 0 {
			break
		}
	}
	return op
}

// TransformFunc is Transform or TransformBroken.
type TransformFunc func(a, b Op) (Op, Op, error)

// Counterexample is a TP1 violation: the two sites end with different text.
type Counterexample struct {
	Doc   string `json:"doc"`
	A     string `json:"a"`
	B     string `json:"b"`
	SiteA string `json:"site_a_text"` // apply(apply(doc, a), b')
	SiteB string `json:"site_b_text"` // apply(apply(doc, b), a')
}

// CheckTP1 runs trials random pairs of concurrent operations through tf and
// counts the pairs where the two sites diverge. It returns the shortest
// counterexample found (shortest document, then shortest operations).
func CheckTP1(rng *rand.Rand, trials, maxDoc int, tf TransformFunc) (failures int, first *Counterexample, err error) {
	for i := 0; i < trials; i++ {
		doc := RandomText(rng, rng.Intn(maxDoc+1))
		n := len([]rune(doc))
		a, b := RandomOp(rng, n), RandomOp(rng, n)
		ap, bp, err := tf(a, b)
		if err != nil {
			return failures, first, err
		}
		x, err1 := Apply(doc, a)
		y, err2 := Apply(doc, b)
		if err1 != nil || err2 != nil {
			return failures, first, ErrBadOp
		}
		if x, err1 = Apply(x, bp); err1 != nil {
			return failures, first, err1
		}
		if y, err2 = Apply(y, ap); err2 != nil {
			return failures, first, err2
		}
		if x == y {
			continue
		}
		failures++
		c := &Counterexample{Doc: doc, A: a.String(), B: b.String(), SiteA: x, SiteB: y}
		if first == nil || len(c.Doc)+len(c.A)+len(c.B) < len(first.Doc)+len(first.A)+len(first.B) {
			first = c
		}
	}
	return failures, first, nil
}
