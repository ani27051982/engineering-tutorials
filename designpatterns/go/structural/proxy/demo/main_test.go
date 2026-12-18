package main

import (
	"testing"

	"tutorials/designpatterns/internal/demotest"
)

// TestDemo runs the demo and compares what it prints with testdata/demo.golden.
func TestDemo(t *testing.T) { demotest.Check(t, main) }
