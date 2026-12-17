//go:build regression

package regression

// Fixture tests for the deployment patterns: sidecar, stranglerfig,
// bluegreen, canary and featureflags. The op scripts mix strings, numbers,
// lists and nulls, so ops are decoded as []any and results are compared as
// JSON (encoding/json writes maps with sorted keys and whole floats without
// a fraction, so equal values give equal text).

import (
	"encoding/json"
	"errors"
	"fmt"
	"slices"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/bluegreen"
	"tutorials/designpatterns/microservices/canary"
	"tutorials/designpatterns/microservices/featureflags"
	"tutorials/designpatterns/microservices/sidecar"
	"tutorials/designpatterns/microservices/stranglerfig"
)

// sameJSON fails the test when got and want do not encode to the same JSON.
func sameJSON(t *testing.T, got, want any) {
	t.Helper()
	g, err := json.Marshal(got)
	if err != nil {
		t.Fatal(err)
	}
	w, err := json.Marshal(want)
	if err != nil {
		t.Fatal(err)
	}
	if string(g) != string(w) {
		t.Errorf("got  %s\nwant %s", g, w)
	}
}

// orError turns an operation's error into the fixture's "error" marker.
func orError(v any, err error) any {
	if err != nil {
		return errorMarker
	}
	return v
}

func str(v any) string { return v.(string) }
func num(v any) int    { return int(v.(float64)) }

func handlerFunc(f func(apigateway.Request) apigateway.Response) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) { return f(r), nil })
}

func TestFixtureSidecar(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name   string `json:"name"`
			Config struct {
				AuthToken       string `json:"auth_token"`
				RetryIdempotent bool   `json:"retry_idempotent"`
			} `json:"config"`
			Steps []struct {
				Op              string `json:"op"`
				Method          string `json:"method"`
				Path            string `json:"path"`
				RequestID       string `json:"request_id"`
				AppStatuses     []int  `json:"app_statuses"`
				AuthToken       string `json:"auth_token"`
				RetryIdempotent bool   `json:"retry_idempotent"`
			} `json:"steps"`
			Expected any `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "sidecar", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			var script []int
			type seen struct{ auth, id string }
			var calls []seen
			app := handlerFunc(func(r apigateway.Request) apigateway.Response {
				calls = append(calls, seen{r.Headers[sidecar.AuthorizationHeader], r.Headers[apigateway.RequestIDHeader]})
				status := 200
				if len(script) > 0 {
					status = script[min(len(calls)-1, len(script)-1)]
				}
				return apigateway.Response{Status: status, Body: r.Method + " " + r.Path}
			})
			s := sidecar.New(app, sidecar.SidecarConfig{AuthToken: c.Config.AuthToken, RetryIdempotent: c.Config.RetryIdempotent}, nil)
			results := []any{}
			for _, step := range c.Steps {
				if step.Op == "reconfigure" {
					s.Reconfigure(sidecar.SidecarConfig{AuthToken: step.AuthToken, RetryIdempotent: step.RetryIdempotent})
					results = append(results, nil)
					continue
				}
				script, calls = step.AppStatuses, nil
				headers := map[string]string{}
				if step.RequestID != "" {
					headers[apigateway.RequestIDHeader] = step.RequestID
				}
				resp, err := s.Handle(apigateway.Request{Method: step.Method, Path: step.Path, Headers: headers})
				if err != nil {
					t.Fatal(err)
				}
				last := calls[len(calls)-1]
				if resp.Headers[apigateway.RequestIDHeader] != last.id {
					t.Errorf("response id %q, app saw %q", resp.Headers[apigateway.RequestIDHeader], last.id)
				}
				results = append(results, map[string]any{
					"status": resp.Status, "attempts": len(calls), "request_id": last.id, "auth_seen": last.auth,
				})
			}
			metrics := []any{}
			for _, m := range s.Metrics() {
				metrics = append(metrics, map[string]any{"route": m.Route, "count": m.Count, "errors": m.Errors})
			}
			sameJSON(t, map[string]any{"results": results, "log": s.Log(), "metrics": metrics}, c.Expected)
		})
	}
}

func TestFixtureStranglerFig(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name          string   `json:"name"`
			ModernDiffers []string `json:"modern_differs"`
			ModernFails   []string `json:"modern_fails"`
			Ops           [][]any  `json:"ops"`
			Expected      []any    `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "stranglerfig", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			modernCalls := 0
			legacy := handlerFunc(func(r apigateway.Request) apigateway.Response {
				return apigateway.Response{Status: 200, Body: "ok:" + r.Path}
			})
			modern := handlerFunc(func(r apigateway.Request) apigateway.Response {
				modernCalls++
				switch {
				case slices.Contains(c.ModernFails, r.Path):
					return apigateway.Response{Status: 500, Body: "boom"}
				case slices.Contains(c.ModernDiffers, r.Path):
					return apigateway.Response{Status: 200, Body: "ok:" + r.Path + ":v2"}
				}
				return apigateway.Response{Status: 200, Body: "ok:" + r.Path}
			})
			router := stranglerfig.New(legacy, modern)
			actual := []any{}
			for _, op := range c.Ops {
				var got any
				switch op[0] {
				case "shadow":
					got = orError(nil, router.Shadow(str(op[1])))
				case "migrate":
					got = orError(nil, router.Migrate(str(op[1])))
				case "rollback":
					got = orError(nil, router.Rollback(str(op[1])))
				case "route":
					got = router.Route(str(op[1]))
				case "handle":
					resp, err := router.Handle(apigateway.Request{Method: str(op[1]), Path: str(op[2])})
					got = orError(fmt.Sprintf("%d:%s", resp.Status, resp.Body), err)
				case "mismatches":
					got = append([]string{}, router.Mismatches()...)
				case "routes":
					got = router.Routes()
				case "modern_calls":
					got = modernCalls
				default:
					t.Fatalf("unknown op %v", op[0])
				}
				actual = append(actual, got)
			}
			sameJSON(t, actual, c.Expected)
		})
	}
}

func TestFixtureBlueGreen(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name           string   `json:"name"`
			InitialVersion string   `json:"initial_version"`
			Unhealthy      []string `json:"unhealthy"`
			Ops            [][]any  `json:"ops"`
			Expected       []any    `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "bluegreen", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			handlerFor := func(version string) apigateway.Handler {
				return handlerFunc(func(r apigateway.Request) apigateway.Response {
					if r.Path == "/health" {
						if slices.Contains(c.Unhealthy, version) {
							return apigateway.Response{Status: 503, Body: "unhealthy"}
						}
						return apigateway.Response{Status: 200, Body: "ok"}
					}
					return apigateway.Response{Status: 200, Body: version}
				})
			}
			d := bluegreen.New(c.InitialVersion, handlerFor(c.InitialVersion), "")
			actual := []any{}
			for _, op := range c.Ops {
				var got any
				var err error
				switch op[0] {
				case "deploy":
					got, err = d.Deploy(str(op[1]), handlerFor(str(op[1])))
				case "begin_switch":
					got, err = d.BeginSwitch()
				case "complete_switch":
					got, err = d.CompleteSwitch()
				case "switch_over":
					got, err = d.SwitchOver()
				case "rollback":
					got, err = d.Rollback()
				case "abort_switch":
					err = d.AbortSwitch()
				case "live":
					got = d.Live()
				case "version":
					got, err = d.VersionOf(str(op[1]))
				case "is_switching":
					got = d.IsSwitching()
				case "serve":
					var resp apigateway.Response
					resp, err = d.Handle(apigateway.Request{Method: "GET", Path: str(op[1])})
					got = resp.Body
				default:
					t.Fatalf("unknown op %v", op[0])
				}
				var de *bluegreen.DeploymentError
				if err != nil && !errors.As(err, &de) {
					t.Fatalf("%v: unexpected error type %T", op, err)
				}
				actual = append(actual, orError(got, err))
			}
			sameJSON(t, actual, c.Expected)
		})
	}
}

func TestFixtureCanary(t *testing.T) {
	var fx struct {
		Stages []int `json:"stages"`
		Hashes []struct {
			Key    string `json:"key"`
			Hash   uint32 `json:"fnv1a32"`
			Bucket int    `json:"bucket"`
		} `json:"hashes"`
		Cases []struct {
			Name   string `json:"name"`
			Config struct {
				Threshold   int `json:"threshold_per_mille"`
				MinRequests int `json:"min_requests"`
			} `json:"config"`
			CanaryStatus int     `json:"canary_status"`
			Ops          [][]any `json:"ops"`
			Expected     []any   `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "canary", &fx)
	if !slices.Equal(canary.CanaryStages[:], fx.Stages) {
		t.Errorf("stages = %v, want %v", canary.CanaryStages, fx.Stages)
	}
	for _, h := range fx.Hashes {
		if got := canary.FNV1a32(h.Key); got != h.Hash {
			t.Errorf("FNV1a32(%q) = %d, want %d", h.Key, got, h.Hash)
		}
		if got := canary.StableBucket(h.Key); got != h.Bucket {
			t.Errorf("StableBucket(%q) = %d, want %d", h.Key, got, h.Bucket)
		}
	}
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			stable := handlerFunc(func(apigateway.Request) apigateway.Response { return apigateway.Response{Status: 200, Body: "stable"} })
			canaryH := handlerFunc(func(apigateway.Request) apigateway.Response {
				return apigateway.Response{Status: c.CanaryStatus, Body: "canary"}
			})
			rel, err := canary.New(stable, canaryH, c.Config.Threshold, c.Config.MinRequests)
			if err != nil {
				t.Fatal(err)
			}
			pair := func(m canary.VersionMetrics) []int { return []int{m.Requests, m.Errors} }
			actual := []any{}
			for _, op := range c.Ops {
				var got any
				var err error
				switch op[0] {
				case "promote":
					got, err = rel.Promote()
				case "rollback":
					err = rel.Rollback()
				case "record":
					err = rel.Record(str(op[1]), op[2].(bool))
				case "percent":
					got = rel.Percent()
				case "state":
					got = rel.State().String()
				case "route":
					got = rel.Route(str(op[1]))
				case "bucket":
					got = canary.StableBucket(str(op[1]))
				case "serve":
					var resp apigateway.Response
					resp, err = rel.Serve(str(op[1]), apigateway.Request{Method: "GET", Path: "/"})
					got = fmt.Sprintf("%s:%d", resp.Body, resp.Status)
				case "metrics":
					var m canary.VersionMetrics
					m, err = rel.Metrics(str(op[1]))
					got = pair(m)
				case "stage_metrics":
					got = pair(rel.StageMetrics())
				default:
					t.Fatalf("unknown op %v", op[0])
				}
				actual = append(actual, orError(got, err))
			}
			sameJSON(t, actual, c.Expected)
		})
	}
}

// flagFromJSON maps a fixture definition (decoded as map[string]any) to a FlagDefinition.
func flagFromJSON(v any) featureflags.FlagDefinition {
	m := v.(map[string]any)
	strs := func(key string) []string {
		var out []string
		for _, s := range m[key].([]any) {
			out = append(out, s.(string))
		}
		return out
	}
	def := featureflags.FlagDefinition{
		Name: str(m["name"]), Enabled: m["enabled"].(bool), DefaultValue: m["default_value"].(bool),
		Allowlist: strs("allowlist"), Denylist: strs("denylist"), RolloutPercent: num(m["rollout_percent"]),
	}
	for _, r := range m["rules"].([]any) {
		rule := r.(map[string]any)
		def.Rules = append(def.Rules, featureflags.AttributeRule{
			Attribute: str(rule["attribute"]), Equals: str(rule["equals"]), Value: rule["value"].(bool),
		})
	}
	return def
}

func TestFixtureFeatureFlags(t *testing.T) {
	var fx struct {
		Reasons []string `json:"reasons"`
		Buckets []struct {
			Flag   string `json:"flag"`
			User   string `json:"user"`
			Key    string `json:"key"`
			Hash   uint32 `json:"fnv1a32"`
			Bucket int    `json:"bucket"`
		} `json:"buckets"`
		Cases []struct {
			Name     string  `json:"name"`
			Flags    []any   `json:"flags"`
			Ops      [][]any `json:"ops"`
			Expected []any   `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "featureflags", &fx)
	reasons := []featureflags.Reason{
		featureflags.ReasonKillSwitch, featureflags.ReasonAllowlist, featureflags.ReasonDenylist, featureflags.ReasonRule,
		featureflags.ReasonRollout, featureflags.ReasonDefault, featureflags.ReasonUnknownFlag,
	}
	sameJSON(t, reasons, fx.Reasons)
	for _, b := range fx.Buckets {
		if b.Key != b.Flag+":"+b.User || canary.FNV1a32(b.Key) != b.Hash || canary.StableBucket(b.Key) != b.Bucket {
			t.Errorf("bucket mismatch for %q", b.Key)
		}
	}
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			flags := featureflags.New()
			for _, f := range c.Flags {
				if err := flags.Define(flagFromJSON(f)); err != nil {
					t.Fatal(err)
				}
			}
			actual := []any{}
			for _, op := range c.Ops {
				var got any
				switch op[0] {
				case "evaluate":
					attrs := map[string]string{}
					for k, v := range op[3].(map[string]any) {
						attrs[k] = v.(string)
					}
					e := flags.Evaluate(str(op[1]), featureflags.EvaluationContext{UserID: str(op[2]), Attributes: attrs}, op[4].(bool))
					got = map[string]any{"value": e.Value, "reason": e.Reason}
				case "kill":
					got = orError(nil, flags.Kill(str(op[1])))
				case "enable":
					got = orError(nil, flags.Enable(str(op[1])))
				case "set_rollout":
					got = orError(nil, flags.SetRollout(str(op[1]), num(op[2])))
				case "define":
					got = orError(nil, flags.Define(flagFromJSON(op[1])))
				default:
					t.Fatalf("unknown op %v", op[0])
				}
				actual = append(actual, got)
			}
			sameJSON(t, actual, c.Expected)
		})
	}
}
