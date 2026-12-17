//go:build regression

// Regression tests: structural.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"testing"

	"tutorials/designpatterns/structural/decorator"
)

func TestFixtureDecorator(t *testing.T) {
	var fx struct {
		Menu struct {
			Bases  map[string]int    `json:"bases"`
			Addons map[string]int    `json:"addons"`
			Names  map[string]string `json:"names"`
		} `json:"menu"`
		Cases []struct {
			Base        string   `json:"base"`
			Addons      []string `json:"addons"`
			Cost        int      `json:"expected_cost"`
			Description string   `json:"expected_description"`
		} `json:"cases"`
	}
	loadFixture(t, "decorator", &fx)

	// The menu in the fixture must match the prices compiled into the code;
	// otherwise the cases below could pass by coincidence.
	for key, cents := range fx.Menu.Bases {
		b, err := decorator.Order(key)
		if err != nil || b.Cost() != cents || b.Description() != fx.Menu.Names[key] {
			t.Errorf("base %s: %v %d %q", key, err, b.Cost(), b.Description())
		}
	}
	for key, cents := range fx.Menu.Addons {
		b, err := decorator.Order("espresso", key)
		if err != nil || b.Cost() != decorator.EspressoCents+cents {
			t.Errorf("add-on %s: %v", key, err)
		}
	}

	for _, c := range fx.Cases {
		b, err := decorator.Order(c.Base, c.Addons...)
		if err != nil {
			t.Errorf("%s %v: %v", c.Base, c.Addons, err)
			continue
		}
		if b.Cost() != c.Cost || b.Description() != c.Description {
			t.Errorf("%s %v = %d %q, want %d %q", c.Base, c.Addons, b.Cost(), b.Description(), c.Cost, c.Description)
		}
	}
}
