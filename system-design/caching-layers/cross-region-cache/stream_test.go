// Unit tests for stream.go: the replication stream: order, lag, jitter, pauses and age.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"testing"
	"time"
)

func drain(s *Stream, now time.Time) (got []int64, times []time.Duration) {
	for {
		c, when, ok := s.Next(now)
		if !ok {
			return got, times
		}
		got, times = append(got, c.Pos), append(times, when.Sub(Epoch))
	}
}

func TestStreamDeliversInOrderAfterTheLag(t *testing.T) {
	m := NewMain()
	s := NewStream(m, "eu", 0, 100*time.Millisecond, 0, 0, Epoch)
	m.Write("a", "1", at(0))
	m.Write("b", "2", at(50*time.Millisecond))
	if got, _ := drain(s, at(99*time.Millisecond)); len(got) != 0 {
		t.Fatalf("delivered %v before the lag had passed", got)
	}
	if got, times := drain(s, at(200*time.Millisecond)); len(got) != 2 || times[0] != 100*time.Millisecond || times[1] != 150*time.Millisecond {
		t.Fatalf("delivered %v at %v", got, times)
	}
}

func TestStreamJitterKeepsOrderAndDoesNotDependOnPolling(t *testing.T) {
	build := func() (*Main, *Stream) {
		m := NewMain()
		for i := 0; i < 200; i++ {
			m.Write("k", "v", at(time.Duration(i)*time.Millisecond))
		}
		return m, NewStream(m, "eu", 0, 100*time.Millisecond, 0.5, 0, Epoch)
	}
	_, once := build()
	pos, atOnce := drain(once, at(time.Minute))
	_, often := build()
	var stepped []time.Duration
	for now := time.Duration(0); now < time.Second; now += time.Millisecond {
		_, ts := drain(often, at(now))
		stepped = append(stepped, ts...)
	}
	if len(atOnce) != 200 || len(stepped) != 200 {
		t.Fatalf("delivered %d and %d of 200", len(atOnce), len(stepped))
	}
	varied := false
	for i := range atOnce {
		if atOnce[i] != stepped[i] || pos[i] != int64(i+1) {
			t.Fatalf("record %d arrived at %v in one poll and %v in many", i+1, atOnce[i], stepped[i])
		}
		if i > 0 && atOnce[i] < atOnce[i-1] {
			t.Fatalf("record %d arrived before the one ahead of it", i+1)
		}
		lag := atOnce[i] - time.Duration(i)*time.Millisecond
		if lag < 50*time.Millisecond {
			t.Fatalf("record %d took %v, less than the lag minus the jitter", i+1, lag)
		}
		varied = varied || lag != 100*time.Millisecond
	}
	if !varied {
		t.Fatal("no jitter at all")
	}
}

func TestStreamPauseHoldsRecordsAndResumeReplaysAtTheApplyRate(t *testing.T) {
	m := NewMain()
	s := NewStream(m, "eu", 0, 100*time.Millisecond, 0, 10*time.Millisecond, Epoch)
	s.Pause()
	for i := 0; i < 3; i++ {
		m.Write("k", "v", at(time.Second))
	}
	if got, _ := drain(s, at(10*time.Second)); len(got) != 0 || s.Backlog() != 3 {
		t.Fatalf("a paused stream delivered %v, backlog %d", got, s.Backlog())
	}
	if age := s.Age(at(10 * time.Second)); age < 10*time.Second {
		t.Fatalf("age %v while paused since the start", age)
	}
	s.Resume(at(10 * time.Second))
	s.Resume(at(20 * time.Second)) // already running: changes nothing
	_, times := drain(s, at(11*time.Second))
	want := []time.Duration{10100 * time.Millisecond, 10110 * time.Millisecond, 10120 * time.Millisecond}
	if len(times) != 3 || times[0] != want[0] || times[1] != want[1] || times[2] != want[2] {
		t.Fatalf("replayed at %v, want %v", times, want)
	}
	if age := s.Age(at(11 * time.Second)); age != 100*time.Millisecond || s.Backlog() != 0 {
		t.Fatalf("after the replay: age %v, backlog %d", age, s.Backlog())
	}
}

func TestStreamAgeFollowsHeartbeatsAndWaitingRecords(t *testing.T) {
	m := NewMain()
	s := NewStream(m, "eu", 0, 100*time.Millisecond, 0, time.Second, Epoch)
	drain(s, at(5*time.Second))
	if age := s.Age(at(5 * time.Second)); age != 100*time.Millisecond {
		t.Fatalf("idle stream has age %v", age)
	}
	m.Write("k", "1", at(5*time.Second))
	m.Write("k", "2", at(5*time.Second))
	drain(s, at(5500*time.Millisecond)) // the second one waits for the apply rate
	if age := s.Age(at(5500 * time.Millisecond)); s.Backlog() != 1 || age != 500*time.Millisecond {
		t.Fatalf("backlog %d, age %v: a waiting record sets the age", s.Backlog(), age)
	}
	s.Pause()
	s.Resume(at(8 * time.Second))
	drain(s, at(8050*time.Millisecond))
	if age := s.Age(at(8050 * time.Millisecond)); age < 3*time.Second {
		t.Fatalf("age %v before the first heartbeat after the pause could arrive", age)
	}
	s.SetLag(10 * time.Millisecond)
	drain(s, at(8060*time.Millisecond))
	if s.Backlog() != 0 {
		t.Fatal("a shorter lag does not apply to waiting records")
	}
}
