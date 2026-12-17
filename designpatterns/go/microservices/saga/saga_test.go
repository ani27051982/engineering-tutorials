// Unit tests for saga.go in the saga package.
//
// Author: Animesh Kumar Dubey

package saga_test

import (
	"errors"
	"reflect"
	"testing"

	"tutorials/designpatterns/microservices/saga"
)

var errDeclined = errors.New("card declined")

func ok() error { return nil }

func TestAllStepsSucceed(t *testing.T) {
	r := saga.New().Add("a", ok, ok).Add("b", ok, ok).Run()
	if r.Status != saga.Completed || r.Err != nil {
		t.Fatalf("result = %+v", r)
	}
	if !reflect.DeepEqual(r.Log, []string{"do:a", "do:b"}) {
		t.Fatalf("log = %v", r.Log)
	}
}

func TestFailureCompensatesInReverse(t *testing.T) {
	var undone []string
	undo := func(name string) func() error {
		return func() error { undone = append(undone, name); return nil }
	}
	shipCalled := false
	r := saga.New().
		Add("reserve", ok, undo("reserve")).
		Add("hold", ok, undo("hold")).
		Add("charge", func() error { return errDeclined }, undo("charge")).
		Add("ship", func() error { shipCalled = true; return nil }, undo("ship")).
		Run()
	if r.Status != saga.Compensated || !errors.Is(r.Err, errDeclined) {
		t.Fatalf("result = %+v", r)
	}
	if shipCalled {
		t.Fatal("step after the failure ran")
	}
	if !reflect.DeepEqual(undone, []string{"hold", "reserve"}) {
		t.Fatalf("undone = %v (the failed step must not be compensated)", undone)
	}
	want := []string{"do:reserve", "do:hold", "fail:charge", "undo:hold", "undo:reserve"}
	if !reflect.DeepEqual(r.Log, want) {
		t.Fatalf("log = %v", r.Log)
	}
}

func TestStepWithoutCompensation(t *testing.T) {
	r := saga.New().Add("read", ok, nil).Add("write", func() error { return errDeclined }, nil).Run()
	if r.Status != saga.Compensated || !reflect.DeepEqual(r.Log, []string{"do:read", "fail:write"}) {
		t.Fatalf("result = %+v", r)
	}
}

func TestCompensationFailureKeepsGoing(t *testing.T) {
	stuck := errors.New("refund api down")
	var undone []string
	r := saga.New().
		Add("a", ok, func() error { undone = append(undone, "a"); return nil }).
		Add("b", ok, func() error { return stuck }).
		Add("c", func() error { return errDeclined }, nil).
		Run()
	if r.Status != saga.CompensationFailed {
		t.Fatalf("status = %s", r.Status)
	}
	if !errors.Is(r.Err, stuck) || !errors.Is(r.Err, errDeclined) {
		t.Fatalf("err = %v", r.Err)
	}
	if !reflect.DeepEqual(undone, []string{"a"}) {
		t.Fatalf("a was not compensated after b's compensation failed")
	}
	want := []string{"do:a", "do:b", "fail:c", "undo-failed:b", "undo:a"}
	if !reflect.DeepEqual(r.Log, want) {
		t.Fatalf("log = %v", r.Log)
	}
}

func TestAddPanicsOnNilAction(t *testing.T) {
	defer func() {
		r := recover()
		err, isErr := r.(error)
		if !isErr || !errors.Is(err, saga.ErrNoAction) {
			t.Fatalf("recovered %v", r)
		}
	}()
	saga.New().Add("x", nil, nil)
}
