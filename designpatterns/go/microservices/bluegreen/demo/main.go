// Command demo runs the Blue/Green Deployment lesson and prints each step.
//
// Two identical environments: one is live, the other idle. A new version is
// deployed to the idle side, health-checked, and then all traffic switches
// at once; the old side stays deployed so rollback is one call. The demo
// also refuses to switch to an unhealthy build and shows the other
// deployment errors. Versions are in-process handlers.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./microservices/bluegreen/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/bluegreen"
)

// version returns a handler that answers /health with healthy's status.
func version(name string, healthy bool) apigateway.Handler {
	return apigateway.HandlerFunc(func(r apigateway.Request) (apigateway.Response, error) {
		if r.Path == bluegreen.DefaultHealthPath {
			if !healthy {
				return apigateway.Response{Status: 500, Body: "db migration pending"}, nil
			}
			return apigateway.Response{Status: 200, Body: "ok"}, nil
		}
		return apigateway.Response{Status: 200, Body: name + " served " + r.Path}, nil
	})
}

func main() {
	fmt.Println("== Blue/green ==")
	d := bluegreen.New("v1", version("v1", true), "")
	serve := func() string {
		r, _ := d.Handle(apigateway.Request{Method: "GET", Path: "/home"})
		return r.Body
	}
	state := func() string {
		b, _ := d.VersionOf(bluegreen.Blue)
		g, _ := d.VersionOf(bluegreen.Green)
		return fmt.Sprintf("live %s (blue=%q green=%q)", d.Live(), b, g)
	}
	fmt.Printf("start -> %s; traffic: %s\n", state(), serve())

	// Edge case: switching with nothing on the idle side is refused.
	if _, err := d.SwitchOver(); err != nil {
		fmt.Printf("SwitchOver() before any deploy -> error: %v\n", err)
	}

	// Deploying touches only the idle side; users still get v1.
	env, _ := d.Deploy("v2", version("v2", true))
	fmt.Printf("Deploy(v2) -> went to %s; %s; traffic: %s\n", env, state(), serve())
	live, _ := d.SwitchOver()
	fmt.Printf("SwitchOver() -> live %s; traffic: %s\n", live, serve())
	live, _ = d.Rollback()
	fmt.Printf("Rollback() -> live %s; traffic: %s (v2 is still deployed on green)\n", live, serve())

	// A broken build fails its health check and never gets traffic.
	_, _ = d.Deploy("v3", version("v3", false))
	if _, err := d.SwitchOver(); err != nil {
		fmt.Printf("Deploy(v3, unhealthy); SwitchOver() -> error: %v; traffic: %s\n", err, serve())
	}

	// Two-phase form: while a switch is in progress, deploys and rollbacks wait.
	_, _ = d.Deploy("v4", version("v4", true))
	target, _ := d.BeginSwitch()
	if _, err := d.Deploy("v5", version("v5", true)); err != nil {
		fmt.Printf("BeginSwitch() -> %s; Deploy(v5) meanwhile -> error: %v\n", target, err)
	}
	live, _ = d.CompleteSwitch()
	fmt.Printf("CompleteSwitch() -> live %s; traffic: %s\n", live, serve())

	if err := d.AbortSwitch(); err != nil {
		fmt.Printf("AbortSwitch() with no switch -> error: %v\n", err)
	}
	if _, err := d.VersionOf("purple"); err != nil {
		fmt.Printf("VersionOf(purple) -> error: %v\n", err)
	}
}
