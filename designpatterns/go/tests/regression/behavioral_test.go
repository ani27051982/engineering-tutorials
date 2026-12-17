//go:build regression

// Regression tests: behavioral.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"reflect"
	"testing"

	"tutorials/designpatterns/behavioral/command"
	"tutorials/designpatterns/behavioral/observer"
	"tutorials/designpatterns/behavioral/state"
	"tutorials/designpatterns/behavioral/strategy"
)

func TestFixtureStrategy(t *testing.T) {
	var fx struct {
		Cases []struct {
			Strategy string         `json:"strategy"`
			Params   map[string]int `json:"params"`
			Unit     int            `json:"unit_price_cents"`
			Qty      int            `json:"quantity"`
			Expected int            `json:"expected_cents"`
		} `json:"cases"`
	}
	loadFixture(t, "strategy", &fx)
	for _, c := range fx.Cases {
		s, err := strategy.FromConfig(c.Strategy, c.Params)
		if err != nil {
			t.Errorf("%s %v: %v", c.Strategy, c.Params, err)
			continue
		}
		got, err := strategy.NewCheckout(s).Quote(c.Unit, c.Qty)
		if err != nil || got != c.Expected {
			t.Errorf("%s %v %dx%d = %d (%v), want %d", c.Strategy, c.Params, c.Unit, c.Qty, got, err, c.Expected)
		}
	}
}

// strArgs checks that every element of a decoded fixture op is a string.
func strArgs(t *testing.T, op []any) []string {
	t.Helper()
	out := make([]string, len(op))
	for i, v := range op {
		s, ok := v.(string)
		if !ok {
			t.Fatalf("op %v: argument %d is %T, want string", op, i, v)
		}
		out[i] = s
	}
	return out
}

func TestFixtureObserver(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name     string     `json:"name"`
			Ops      [][]string `json:"ops"`
			Expected []string   `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "observer", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			bus := observer.NewEventBus()
			got := []string{}
			sub := func(name string) observer.Subscriber {
				return observer.NewSubscriber(name, func(_, msg string) { got = append(got, name+":"+msg) })
			}
			for _, op := range c.Ops {
				switch op[0] {
				case "subscribe":
					bus.Subscribe(sub(op[1]), op[2])
				case "unsubscribe":
					bus.Unsubscribe(op[1], op[2])
				case "publish":
					bus.Publish(op[1], op[2])
				default:
					t.Fatalf("unknown op %v", op)
				}
			}
			if !reflect.DeepEqual(got, c.Expected) {
				t.Fatalf("got %v, want %v", got, c.Expected)
			}
		})
	}
}

func TestFixtureCommand(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name     string   `json:"name"`
			Ops      [][]any  `json:"ops"`
			Expected []string `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "command", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			e := command.NewEditor()
			for i, op := range c.Ops {
				var err error
				switch op[0] {
				case "append":
					err = e.Append(strArgs(t, op[1:])[0])
				case "delete":
					n, ok := op[1].(float64) // encoding/json decodes numbers as float64
					if !ok {
						t.Fatalf("delete arg %v", op[1])
					}
					err = e.Delete(int(n))
				case "undo":
					err = e.Undo()
				case "redo":
					err = e.Redo()
				default:
					t.Fatalf("unknown op %v", op)
				}
				if err != nil {
					t.Fatalf("op %d %v: %v", i, op, err)
				}
				if e.Text() != c.Expected[i] {
					t.Fatalf("after op %d %v text = %q, want %q", i, op, e.Text(), c.Expected[i])
				}
			}
		})
	}
}

func TestFixtureState(t *testing.T) {
	var fx struct {
		Initial string `json:"initial_state"`
		Cases   []struct {
			Name     string   `json:"name"`
			Events   []string `json:"events"`
			Expected []string `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "state", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			o := state.NewOrder("fixture")
			if string(o.Status()) != fx.Initial {
				t.Fatalf("initial = %s, want %s", o.Status(), fx.Initial)
			}
			for i, ev := range c.Events {
				before := o.Status()
				var got string
				if err := o.Apply(ev); err != nil {
					got = errorMarker
					if o.Status() != before {
						t.Fatalf("event %s failed but state moved %s -> %s", ev, before, o.Status())
					}
				} else {
					got = string(o.Status())
				}
				if got != c.Expected[i] {
					t.Fatalf("event %d %q -> %s, want %s", i, ev, got, c.Expected[i])
				}
			}
		})
	}
}
