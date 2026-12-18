// A small text table for the load-test output.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"fmt"
	"strings"
)

// Table is a text table with a header row.
type Table struct {
	Head []string
	Rows [][]string
}

// Add appends a row; values are formatted with %v (ints with thousands separators).
func (t *Table) Add(values ...any) {
	row := make([]string, len(values))
	for i, v := range values {
		switch x := v.(type) {
		case int:
			row[i] = Thousands(x)
		default:
			row[i] = fmt.Sprint(v)
		}
	}
	t.Rows = append(t.Rows, row)
}

// Thousands formats 12345 as 12,345.
func Thousands(n int) string {
	s := fmt.Sprint(n)
	neg := strings.HasPrefix(s, "-")
	s = strings.TrimPrefix(s, "-")
	var b strings.Builder
	for i, c := range s {
		if i > 0 && (len(s)-i)%3 == 0 {
			b.WriteByte(',')
		}
		b.WriteRune(c)
	}
	if neg {
		return "-" + b.String()
	}
	return b.String()
}

func (t *Table) String() string {
	w := make([]int, len(t.Head))
	for i, h := range t.Head {
		w[i] = len(h)
	}
	for _, r := range t.Rows {
		for i, c := range r {
			w[i] = max(w[i], len(c))
		}
	}
	var b strings.Builder
	line := func(cells []string) {
		for i, c := range cells {
			if i == 0 {
				fmt.Fprintf(&b, "%-*s", w[i], c)
			} else {
				fmt.Fprintf(&b, "  %*s", w[i], c)
			}
		}
		b.WriteByte('\n')
	}
	line(t.Head)
	for _, r := range t.Rows {
		line(r)
	}
	return b.String()
}
