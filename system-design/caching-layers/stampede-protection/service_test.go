// Unit test for service.go; the service as a whole is tested over HTTP in
// tests/integration.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"testing"
	"time"
)

// Requests read their policy without a lock while they run, so a change
// must not touch the policy they hold (it was a data race).
func TestChangedLockTimeoutLeavesRunningRequestsAlone(t *testing.T) {
	s, err := NewService(ServiceConfig{})
	if err != nil {
		t.Fatal(err)
	}
	old, _ := s.policy(ModeLease)
	s.SetLockTimeout(time.Second)
	if old.LockTimeout != 500*time.Millisecond {
		t.Errorf("the policy of a running request changed to %v", old.LockTimeout)
	}
	if now, _ := s.policy(ModeLease); now.LockTimeout != time.Second {
		t.Errorf("new requests get %v", now.LockTimeout)
	}
}
