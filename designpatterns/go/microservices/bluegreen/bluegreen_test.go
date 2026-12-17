// Unit tests for bluegreen.go in the bluegreen package.
//
// Author: Animesh Kumar Dubey

package bluegreen_test

import (
	"errors"
	"testing"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/bluegreen"
)

// version answers its health path with health and every other path with name.
func version(name string, health int) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		if r.Path == "/health" {
			return apigateway.Response{Status: health}, nil
		}
		return apigateway.Response{Status: 200, Body: name}, nil
	})
}

func body(t *testing.T, d *bluegreen.BlueGreenDeployment) string {
	t.Helper()
	resp, err := d.Handle(apigateway.Request{Method: "GET", Path: "/"})
	if err != nil {
		t.Fatal(err)
	}
	return resp.Body
}

// must unwraps a (name, error) result: must(t)(d.Deploy(...)).
func must(t *testing.T) func(string, error) string {
	return func(v string, err error) string {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
		return v
	}
}

func TestInitialState(t *testing.T) {
	d := bluegreen.New("v1", version("v1", 200), "")
	if d.Live() != bluegreen.Blue || d.Idle() != bluegreen.Green || d.IsSwitching() {
		t.Fatal("bad initial state")
	}
	if must(t)(d.VersionOf(bluegreen.Blue)) != "v1" || must(t)(d.VersionOf(bluegreen.Green)) != "" || body(t, d) != "v1" {
		t.Fatal("bad versions")
	}
}

func TestDeployIsInvisibleUntilTheSwitch(t *testing.T) {
	d := bluegreen.New("v1", version("v1", 200), "")
	if must(t)(d.Deploy("v2", version("v2", 200))) != bluegreen.Green || body(t, d) != "v1" {
		t.Fatal("deploy leaked")
	}
	if must(t)(d.SwitchOver()) != bluegreen.Green || body(t, d) != "v2" {
		t.Fatal("switch failed")
	}
	if must(t)(d.Deploy("v3", version("v3", 200))) != bluegreen.Blue {
		t.Fatal("next deploy should go to blue")
	}
}

func TestRollbackIsInstantAndToggles(t *testing.T) {
	d := bluegreen.New("v1", version("v1", 200), "")
	d.Deploy("v2", version("v2", 200))
	d.SwitchOver()
	if must(t)(d.Rollback()) != bluegreen.Blue || body(t, d) != "v1" {
		t.Fatal("rollback")
	}
	if must(t)(d.Rollback()) != bluegreen.Green || body(t, d) != "v2" {
		t.Fatal("roll forward")
	}
}

func TestEmptyOrUnhealthyIdleIsRefused(t *testing.T) {
	d := bluegreen.New("v1", version("v1", 200), "")
	if _, err := d.SwitchOver(); !errors.Is(err, bluegreen.ErrNothingDeployed) {
		t.Fatal(err)
	}
	d.Deploy("v2", version("v2", 503))
	if _, err := d.SwitchOver(); !errors.Is(err, bluegreen.ErrUnhealthy) {
		t.Fatal(err)
	}
	var de *bluegreen.DeploymentError
	if _, err := d.BeginSwitch(); !errors.As(err, &de) {
		t.Fatalf("%T is not a *DeploymentError", err)
	}
	if d.Live() != bluegreen.Blue {
		t.Fatal("live changed")
	}
}

func TestHealthCheckErrorCountsAsUnhealthy(t *testing.T) {
	d := bluegreen.New("v1", version("v1", 200), "")
	d.Deploy("v2", apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{}, errors.New("not started")
	}))
	if _, err := d.BeginSwitch(); !errors.Is(err, bluegreen.ErrUnhealthy) || d.IsSwitching() {
		t.Fatal(err)
	}
}

func TestCustomHealthPath(t *testing.T) {
	var paths []string
	d := bluegreen.New("v1", version("v1", 200), "/ready")
	d.Deploy("v2", apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		paths = append(paths, r.Path)
		if r.Path == "/ready" {
			return apigateway.Response{Status: 200}, nil
		}
		return apigateway.Response{Status: 404}, nil
	}))
	if must(t)(d.SwitchOver()) != bluegreen.Green || len(paths) != 1 || paths[0] != "/ready" {
		t.Fatal(paths)
	}
}

func TestSwitchInProgressGuards(t *testing.T) {
	d := bluegreen.New("v1", version("v1", 200), "")
	d.Deploy("v2", version("v2", 200))
	if must(t)(d.BeginSwitch()) != bluegreen.Green || !d.IsSwitching() || body(t, d) != "v1" {
		t.Fatal("begin")
	}
	if _, err := d.Deploy("v3", version("v3", 200)); !errors.Is(err, bluegreen.ErrSwitchInProgress) {
		t.Fatal(err)
	}
	if _, err := d.BeginSwitch(); !errors.Is(err, bluegreen.ErrSwitchInProgress) {
		t.Fatal(err)
	}
	if _, err := d.Rollback(); !errors.Is(err, bluegreen.ErrSwitchInProgress) {
		t.Fatal(err)
	}
	if must(t)(d.CompleteSwitch()) != bluegreen.Green {
		t.Fatal("complete")
	}
	if _, err := d.CompleteSwitch(); !errors.Is(err, bluegreen.ErrNoSwitch) {
		t.Fatal(err)
	}
}

func TestAbortKeepsTheOldVersionLive(t *testing.T) {
	d := bluegreen.New("v1", version("v1", 200), "")
	if err := d.AbortSwitch(); !errors.Is(err, bluegreen.ErrNoSwitch) {
		t.Fatal(err)
	}
	d.Deploy("v2", version("v2", 200))
	d.BeginSwitch()
	if err := d.AbortSwitch(); err != nil || d.IsSwitching() || d.Live() != bluegreen.Blue || body(t, d) != "v1" {
		t.Fatal("abort")
	}
}

func TestUnknownEnvironmentAndNothingToRollBackTo(t *testing.T) {
	d := bluegreen.New("v1", version("v1", 200), "")
	if _, err := d.VersionOf("purple"); !errors.Is(err, bluegreen.ErrUnknownEnvironment) {
		t.Fatal(err)
	}
	if _, err := d.Rollback(); !errors.Is(err, bluegreen.ErrNoRollbackTarget) {
		t.Fatal(err)
	}
}
