//go:build regression

// Regression tests: microservices.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"reflect"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/circuitbreaker"
	"tutorials/designpatterns/microservices/retry"
	"tutorials/designpatterns/microservices/saga"
)

func TestFixtureAPIGateway(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name     string      `json:"name"`
			Routes   [][2]string `json:"routes"`
			Requests []struct {
				Path     string `json:"path"`
				Expected string `json:"expected"`
			} `json:"requests"`
		} `json:"cases"`
	}
	loadFixture(t, "apigateway", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			r := apigateway.NewRouter()
			for _, rt := range c.Routes {
				if err := r.Add(rt[0], rt[1]); err != nil {
					t.Fatal(err)
				}
			}
			for _, req := range c.Requests {
				if got := r.Resolve(req.Path); got != req.Expected {
					t.Errorf("Resolve(%q) = %q, want %q", req.Path, got, req.Expected)
				}
			}
		})
	}
}

type msClock struct{ t time.Time }

func (c *msClock) Now() time.Time { return c.t }

func TestFixtureCircuitBreaker(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name      string `json:"name"`
			Threshold int    `json:"failure_threshold"`
			ResetMS   int64  `json:"reset_timeout_ms"`
			Steps     []struct {
				T       int64  `json:"t"`
				Outcome string `json:"outcome"`
			} `json:"steps"`
			Expected []struct {
				Result string `json:"result"`
				State  string `json:"state"`
			} `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "circuitbreaker", &fx)
	errBackend := errors.New("backend failure")
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			clock := &msClock{}
			b, err := circuitbreaker.New(c.Threshold, time.Duration(c.ResetMS)*time.Millisecond, clock.Now)
			if err != nil {
				t.Fatal(err)
			}
			for i, step := range c.Steps {
				clock.t = time.UnixMilli(step.T)
				err := b.Call(func() error {
					if step.Outcome == "failure" {
						return errBackend
					}
					return nil
				})
				result := "ok"
				switch {
				case errors.Is(err, circuitbreaker.ErrOpen):
					result = "rejected"
				case err != nil:
					result = "error"
				}
				want := c.Expected[i]
				if result != want.Result || b.State().String() != want.State {
					t.Fatalf("step %d (t=%d %s): got %s/%s, want %s/%s",
						i, step.T, step.Outcome, result, b.State(), want.Result, want.State)
				}
			}
		})
	}
}

func TestFixtureRetry(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name   string `json:"name"`
			Config struct {
				MaxAttempts int   `json:"max_attempts"`
				BaseDelayMS int64 `json:"base_delay_ms"`
				Multiplier  int   `json:"multiplier"`
				MaxDelayMS  int64 `json:"max_delay_ms"`
			} `json:"config"`
			Outcomes []string `json:"outcomes"`
			Expected struct {
				Result   string  `json:"result"`
				Attempts int     `json:"attempts"`
				DelaysMS []int64 `json:"delays_ms"`
			} `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "retry", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			delays := []int64{}
			p := retry.Policy{
				MaxAttempts: c.Config.MaxAttempts,
				BaseDelay:   time.Duration(c.Config.BaseDelayMS) * time.Millisecond,
				Multiplier:  c.Config.Multiplier,
				MaxDelay:    time.Duration(c.Config.MaxDelayMS) * time.Millisecond,
				Sleep:       func(d time.Duration) { delays = append(delays, d.Milliseconds()) },
			}
			attempts, err := p.Do(func(attempt int) error {
				// The reference treats a missing outcome as a failure.
				if attempt <= len(c.Outcomes) && c.Outcomes[attempt-1] == "ok" {
					return nil
				}
				return errors.New("fail")
			})
			result := "ok"
			if err != nil {
				result = errorMarker
			}
			if result != c.Expected.Result || attempts != c.Expected.Attempts || !reflect.DeepEqual(delays, c.Expected.DelaysMS) {
				t.Fatalf("got %s/%d/%v, want %s/%d/%v", result, attempts, delays,
					c.Expected.Result, c.Expected.Attempts, c.Expected.DelaysMS)
			}
		})
	}
}

func TestFixtureSaga(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name  string `json:"name"`
			Steps []struct {
				Name string `json:"name"`
				Fail bool   `json:"fail"`
			} `json:"steps"`
			Expected struct {
				Status string   `json:"status"`
				Log    []string `json:"log"`
			} `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "saga", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			s := saga.New()
			for _, step := range c.Steps {
				fail := step.Fail
				s.Add(step.Name,
					func() error {
						if fail {
							return errors.New("step failed")
						}
						return nil
					},
					func() error { return nil })
			}
			r := s.Run()
			if string(r.Status) != c.Expected.Status || !reflect.DeepEqual(r.Log, c.Expected.Log) {
				t.Fatalf("got %s %v, want %s %v", r.Status, r.Log, c.Expected.Status, c.Expected.Log)
			}
		})
	}
}
