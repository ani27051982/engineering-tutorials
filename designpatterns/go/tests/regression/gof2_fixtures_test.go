//go:build regression

// Regression tests: gof2 fixtures.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"reflect"
	"testing"

	cor "tutorials/designpatterns/behavioral/chainofresponsibility"
	"tutorials/designpatterns/behavioral/iterator"
	"tutorials/designpatterns/behavioral/mediator"
	"tutorials/designpatterns/behavioral/memento"
)

// Fixture values decode into `any`, so a result list is []any of string,
// bool, float64, nil or []any. Building the actual results the same way lets
// reflect.DeepEqual compare them directly.

func TestFixtureChainOfResponsibility(t *testing.T) {
	var fx struct {
		Limits map[string]int64 `json:"limits"`
		Order  []string         `json:"order"`
		Cases  []struct {
			Name   string `json:"name"`
			Inputs struct {
				AmountCents int64 `json:"amount_cents"`
			} `json:"inputs"`
			Expected any `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "chainofresponsibility", &fx)

	var order []string
	limits := map[string]int64{}
	for h := cor.DefaultChain(); h != nil; h = h.NextHandler() {
		order = append(order, h.Name())
		limits[h.Name()] = h.LimitCents()
	}
	if !reflect.DeepEqual(order, fx.Order) || !reflect.DeepEqual(limits, fx.Limits) {
		t.Fatalf("chain %v %v, fixture %v %v", order, limits, fx.Order, fx.Limits)
	}

	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			var got any
			res, err := cor.Approve(cor.DefaultChain(), c.Inputs.AmountCents)
			switch {
			case errors.Is(err, cor.ErrNegativeAmount):
				got = errorMarker
			case err != nil:
				t.Fatal(err)
			default:
				path := []any{}
				for _, p := range res.Path {
					path = append(path, p)
				}
				got = map[string]any{"approved_by": res.ApprovedBy, "path": path}
			}
			if !reflect.DeepEqual(got, c.Expected) {
				t.Fatalf("got %v, want %v", got, c.Expected)
			}
		})
	}
}

func TestFixtureIterator(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name  string `json:"name"`
			Songs []struct {
				Title string `json:"title"`
				Genre string `json:"genre"`
			} `json:"songs"`
			Iterator struct {
				Kind     string `json:"kind"`
				Genre    string `json:"genre"`
				PageSize int    `json:"page_size"`
			} `json:"iterator"`
			Ops      [][]any `json:"ops"`
			Expected []any   `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "iterator", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			p := &iterator.Playlist{}
			for _, s := range c.Songs {
				p.Add(s.Title, s.Genre)
			}
			var it iterator.Iterator[iterator.Song]
			var api *iterator.PagedSongAPI
			switch c.Iterator.Kind {
			case "forward":
				it = p.Iterator()
			case "reverse":
				it = p.ReverseIterator()
			case "genre":
				it = p.GenreIterator(c.Iterator.Genre)
			case "paged":
				var err error
				if api, err = iterator.NewPagedSongAPI(p.Songs(), c.Iterator.PageSize); err != nil {
					t.Fatal(err)
				}
				it = iterator.NewPaginatedIterator(api)
			default:
				t.Fatalf("unknown kind %q", c.Iterator.Kind)
			}
			got := []any{}
			for _, op := range c.Ops {
				switch op[0] {
				case "has_next":
					got = append(got, it.HasNext())
				case "next":
					s, err := it.Next()
					if errors.Is(err, iterator.ErrExhausted) {
						got = append(got, errorMarker)
					} else {
						got = append(got, s.Title)
					}
				case "drain":
					rest := []any{}
					for it.HasNext() {
						s, _ := it.Next()
						rest = append(rest, s.Title)
					}
					got = append(got, rest)
				case "fetches":
					got = append(got, float64(api.FetchCount()))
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

func TestFixtureMediator(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name     string     `json:"name"`
			Ops      [][]string `json:"ops"`
			Expected struct {
				Results []any               `json:"results"`
				Logs    map[string][]string `json:"logs"`
			} `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "mediator", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			room := mediator.NewChatRoom()
			users := map[string]*mediator.User{}
			user := func(name string) *mediator.User {
				if users[name] == nil {
					users[name] = mediator.NewUser(name, room)
				}
				return users[name]
			}
			// result turns (value, err) into the fixture encoding.
			result := func(v any, err error) any {
				if err != nil {
					return errorMarker
				}
				return v
			}
			results := []any{}
			for _, op := range c.Ops {
				switch op[0] {
				case "join":
					results = append(results, result(nil, room.Join(user(op[1]))))
				case "leave":
					results = append(results, result(nil, room.Leave(user(op[1]))))
				case "send":
					n, err := user(op[1]).Send(op[2])
					results = append(results, result(float64(n), err))
				case "send_to":
					user(op[2])
					results = append(results, result(nil, user(op[1]).SendTo(op[2], op[3])))
				default:
					t.Fatalf("unknown op %v", op)
				}
			}
			logs := map[string][]string{}
			for name, u := range users {
				logs[name] = u.Received()
			}
			if !reflect.DeepEqual(results, c.Expected.Results) {
				t.Errorf("results %v, want %v", results, c.Expected.Results)
			}
			if !reflect.DeepEqual(logs, c.Expected.Logs) {
				t.Errorf("logs %v, want %v", logs, c.Expected.Logs)
			}
		})
	}
}

func TestFixtureMemento(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name       string  `json:"name"`
			MaxHistory int     `json:"max_history"`
			Ops        [][]any `json:"ops"`
			Expected   []any   `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "memento", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			e := memento.NewEditor()
			h, err := memento.NewHistory[memento.Snapshot](c.MaxHistory)
			if err != nil {
				t.Fatal(err)
			}
			result := func(err error) any {
				if err != nil {
					return errorMarker
				}
				return nil
			}
			got := []any{}
			for _, op := range c.Ops {
				switch op[0] {
				case "type":
					e.Type(op[1].(string))
					got = append(got, nil)
				case "move":
					got = append(got, result(e.MoveTo(int(op[1].(float64)))))
				case "backspace":
					got = append(got, result(e.Backspace(int(op[1].(float64)))))
				case "save":
					h.Push(e.Save())
					got = append(got, float64(h.Size()))
				case "undo":
					s, err := h.Pop()
					if err == nil {
						err = e.Restore(s)
					}
					got = append(got, result(err))
				case "text":
					got = append(got, e.Text())
				case "cursor":
					got = append(got, float64(e.Cursor()))
				case "history_size":
					got = append(got, float64(h.Size()))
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
