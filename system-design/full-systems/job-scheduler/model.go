// The data model: job definitions, runs (one per fire time), workflow runs
// and the policies a job carries. The README's "Data model" section maps
// these to tables, keys and indexes.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"errors"
	"fmt"
	"sort"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

// Kind of job.
const (
	KindCron = "cron" // fires on a cron schedule
	KindOnce = "once" // fires once at RunAt (a delayed job)
)

// Misfire policies: what to do with fire times missed while no scheduler
// could fire them (an outage, a long pause).
const (
	MisfireFireOnce = "fire_once_now" // one catch-up run (for the latest missed time), then the normal schedule
	MisfireFireAll  = "fire_all"      // one run for every missed time
	MisfireSkip     = "skip"          // drop missed times, wait for the next one
)

// Concurrency policies for runs of the same job (Kubernetes CronJob names).
const (
	ConcurrencyAllow   = "allow"   // runs may overlap
	ConcurrencyForbid  = "forbid"  // skip a fire while the previous run is still active (missed times of fire_all wait for it)
	ConcurrencyReplace = "replace" // cancel the active run, start the new one
)

// Fairness modes of the dispatch queue.
const (
	FairFIFO = "fifo" // one queue in arrival order: a bulk tenant delays everyone
	FairWFQ  = "wfq"  // weighted fair queuing between tenants (start-time fair queuing)
)

// Priority orders runs within one tenant. The empty value means normal,
// so a spec that forgets the field is never promoted by accident.
type Priority string

// Priorities within a tenant.
const (
	PriorityHigh   Priority = "high"
	PriorityNormal Priority = "normal"
	PriorityLow    Priority = "low"
)

// Rank is 0 for high, 1 for normal and 2 for low (lower is more urgent).
func (p Priority) Rank() int {
	switch p {
	case PriorityHigh:
		return 0
	case PriorityLow:
		return 2
	}
	return 1
}

// Run states.
const (
	RunScheduled      = "scheduled"       // created, waiting for its due time (spread window, smear) or behind a catch-up run
	RunQueued         = "queued"          // due, waiting for a worker
	RunRunning        = "running"         // leased by a worker
	RunRetryWait      = "retry_wait"      // failed, waiting for its backoff
	RunSucceeded      = "succeeded"       // done
	RunDead           = "dead"            // failed MaxAttempts times: in the dead-letter queue
	RunCancelled      = "cancelled"       // cancelled by the API or replaced
	RunSkipped        = "skipped"         // not started: the previous run was still active (forbid)
	RunUpstreamFailed = "upstream_failed" // a workflow step whose dependency died
)

// Terminal reports whether a run (or workflow run) state is final.
func Terminal(state string) bool {
	switch state {
	case RunSucceeded, RunDead, RunCancelled, RunSkipped, RunUpstreamFailed, WorkflowFailed:
		return true
	}
	return false
}

// WorkSpec is what a worker does for a run. A real scheduler carries an
// opaque payload (an HTTP call, a container image); this lesson's workers
// sleep for Duration and can be told to fail or crash, so tests and load
// tests can drive every path.
type WorkSpec struct {
	Duration      time.Duration `json:"duration"`
	FailAttempts  int           `json:"fail_attempts,omitempty"`  // the first N attempts return an error
	CrashAttempts int           `json:"crash_attempts,omitempty"` // the first N attempts apply the effect, then the worker dies without acking
	AlwaysFail    bool          `json:"always_fail,omitempty"`    // a poison job: every attempt fails
}

// StepSpec is one step of a workflow (a node of the DAG).
type StepSpec struct {
	Name      string   `json:"name"`
	DependsOn []string `json:"depends_on,omitempty"`
	Work      WorkSpec `json:"work"`
}

// JobSpec is a job definition as the API accepts it.
type JobSpec struct {
	Tenant      string        `json:"tenant"`
	Name        string        `json:"name"`
	Cron        string        `json:"cron,omitempty"`      // cron jobs
	TimeZone    string        `json:"time_zone,omitempty"` // IANA name, default UTC
	RunAt       time.Time     `json:"run_at,omitempty"`    // one-off jobs
	Priority    Priority      `json:"priority"`
	MaxAttempts int           `json:"max_attempts"`
	Timeout     time.Duration `json:"timeout"`
	Concurrency string        `json:"concurrency"`
	Misfire     string        `json:"misfire"`
	Window      time.Duration `json:"window,omitempty"` // may start anywhere in [t, t+Window): spreads the midnight herd
	Work        WorkSpec      `json:"work"`
	Workflow    []StepSpec    `json:"workflow,omitempty"`
}

// Kind returns KindCron or KindOnce.
func (s JobSpec) Kind() string {
	if s.Cron != "" {
		return KindCron
	}
	return KindOnce
}

// Defaults fills unset policies.
func (s *JobSpec) Defaults() {
	if s.MaxAttempts <= 0 {
		s.MaxAttempts = 3
	}
	if s.Timeout <= 0 {
		s.Timeout = 30 * time.Second
	}
	if s.Concurrency == "" {
		s.Concurrency = ConcurrencyForbid
	}
	if s.Misfire == "" {
		s.Misfire = MisfireFireOnce
	}
	if s.Tenant == "" {
		s.Tenant = "default"
	}
	if s.Priority == "" {
		s.Priority = PriorityNormal
	}
}

// Validate checks a spec (after Defaults) and parses its schedule.
func (s JobSpec) Validate() (*Schedule, *time.Location, error) {
	loc, err := LoadZone(s.TimeZone)
	if err != nil {
		return nil, nil, fmt.Errorf("time_zone: %w", err)
	}
	switch s.Priority {
	case PriorityHigh, PriorityNormal, PriorityLow:
	default:
		return nil, nil, errors.New("priority must be high, normal or low")
	}
	switch s.Concurrency {
	case ConcurrencyAllow, ConcurrencyForbid, ConcurrencyReplace:
	default:
		return nil, nil, fmt.Errorf("concurrency must be allow, forbid or replace, not %q", s.Concurrency)
	}
	switch s.Misfire {
	case MisfireFireOnce, MisfireFireAll, MisfireSkip:
	default:
		return nil, nil, fmt.Errorf("misfire must be fire_once_now, fire_all or skip, not %q", s.Misfire)
	}
	if s.Window < 0 || s.Window > 24*time.Hour {
		return nil, nil, errors.New("window must be between 0 and 24h")
	}
	for field, name := range map[string]string{"tenant": s.Tenant, "name": s.Name} {
		if err := checkName(field, name); err != nil {
			return nil, nil, err
		}
	}
	if !s.RunAt.IsZero() && (s.RunAt.Year() < 1970 || s.RunAt.Year() > 2200) {
		return nil, nil, errors.New("run_at must be between the years 1970 and 2200") // the due index counts in int64 nanoseconds
	}
	if len(s.Workflow) > MaxWorkflowSteps {
		return nil, nil, fmt.Errorf("workflow: %d steps, at most %d are allowed", len(s.Workflow), MaxWorkflowSteps)
	}
	for _, st := range s.Workflow {
		if err := checkName("workflow step", st.Name); err != nil {
			return nil, nil, err
		}
		if len(st.DependsOn) > MaxWorkflowSteps {
			return nil, nil, fmt.Errorf("workflow: step %q has more than %d dependencies", st.Name, MaxWorkflowSteps)
		}
	}
	if len(s.Workflow) > 0 {
		if _, err := TopoOrder(s.Workflow); err != nil {
			return nil, nil, err
		}
	}
	switch {
	case s.Cron == "" && s.RunAt.IsZero():
		return nil, nil, errors.New("give either cron (recurring) or run_at (one-off)")
	case s.Cron != "" && !s.RunAt.IsZero():
		return nil, nil, errors.New("give cron or run_at, not both")
	case s.Cron == "":
		return nil, loc, nil
	}
	sched, err := ParseCron(s.Cron)
	if err != nil {
		return nil, nil, err
	}
	if sched.Next(Epoch, loc).IsZero() {
		return nil, nil, fmt.Errorf("cron %q: %w", s.Cron, ErrNeverFires)
	}
	return sched, loc, nil
}

// checkName bounds a name a client chose: it ends up in map keys, metric
// labels and every log line.
func checkName(field, name string) error {
	if len(name) > 128 || !utf8.ValidString(name) || strings.ContainsFunc(name, unicode.IsControl) {
		return fmt.Errorf("%s must be at most 128 bytes of text without control characters", field)
	}
	return nil
}

// MaxWorkflowSteps bounds a workflow: every step costs work under the
// store's lock, so an unbounded DAG would stall every tenant.
const MaxWorkflowSteps = 100

// TopoOrder validates a workflow DAG (unique names, known dependencies, no
// cycle) and returns its steps in a dependency order (Kahn's algorithm,
// ties broken by name so the order is deterministic).
func TopoOrder(steps []StepSpec) ([]string, error) {
	deps := map[string][]string{}
	for _, st := range steps {
		if st.Name == "" {
			return nil, errors.New("workflow: a step has no name")
		}
		if _, dup := deps[st.Name]; dup {
			return nil, fmt.Errorf("workflow: step %q defined twice", st.Name)
		}
		deps[st.Name] = st.DependsOn
	}
	indeg := map[string]int{}
	children := map[string][]string{}
	for name, ds := range deps {
		indeg[name] += 0
		for _, d := range ds {
			if _, ok := deps[d]; !ok {
				return nil, fmt.Errorf("workflow: step %q depends on unknown step %q", name, d)
			}
			indeg[name]++
			children[d] = append(children[d], name)
		}
	}
	var ready, order []string
	for name, n := range indeg {
		if n == 0 {
			ready = append(ready, name)
		}
	}
	for len(ready) > 0 {
		sort.Strings(ready)
		n := ready[0]
		ready = ready[1:]
		order = append(order, n)
		for _, c := range children[n] {
			if indeg[c]--; indeg[c] == 0 {
				ready = append(ready, c)
			}
		}
	}
	if len(order) != len(deps) {
		var stuck []string
		for name, n := range indeg {
			if n > 0 {
				stuck = append(stuck, name)
			}
		}
		sort.Strings(stuck)
		return nil, fmt.Errorf("workflow: cycle among steps %s", strings.Join(stuck, ", "))
	}
	return order, nil
}

// Job is a stored job definition plus its scheduling state.
type Job struct {
	ID        string
	Spec      JobSpec
	Partition int
	Version   int64 // bumped on every change of the definition (pause, resume, edit)
	Paused    bool
	Deleted   bool
	NextFire  time.Time // nominal next fire time; zero: nothing left to fire
	LastFire  time.Time // nominal time of the last fire
	CreatedAt time.Time

	schedule *Schedule
	loc      *time.Location
	active   map[string]bool // ids of runs (or workflow runs) still queued or running
	line     []fire          // fires that wait for the active run, oldest first (fire_all with forbid)
	behind   bool            // still working off missed times: new fires join the line
	held     bool            // the line is full: out of the due index until it is half empty
}

// fire is a run (or workflow run) that has been created, with what its
// start needs.
type fire struct {
	id    string
	pr    PlannedRun
	node  string
	token uint64
}

// JobView is a copy of a job safe to hand out of the store.
type JobView struct {
	ID          string    `json:"job_id"`
	Spec        JobSpec   `json:"spec"`
	Kind        string    `json:"kind"`
	Partition   int       `json:"partition"`
	Version     int64     `json:"version"`
	Paused      bool      `json:"paused"`
	Deleted     bool      `json:"deleted"`
	NextFire    time.Time `json:"next_fire"`
	LastFire    time.Time `json:"last_fire"`
	ActiveRuns  int       `json:"active_runs"`
	schedule    *Schedule
	loc         *time.Location
	PlannedNext time.Time `json:"planned_next"` // NextFire plus the job's spread offset
}

// Next returns the nominal fire time after t (zero for one-off jobs).
func (v JobView) Next(t time.Time) time.Time {
	if v.schedule == nil {
		return time.Time{}
	}
	return v.schedule.Next(t, v.loc)
}

// PlannedAt is the time a fire is meant to start: the nominal time plus
// the job's deterministic offset inside its spread window.
func PlannedAt(jobID string, nominal time.Time, window time.Duration) time.Time {
	return nominal.Add(SpreadOffset(jobID, nominal, window))
}

// Run is one execution of a job for one scheduled time (or one step of a
// workflow run). Its idempotency key is job id + scheduled time (+ step).
type Run struct {
	ID          string        `json:"run_id"`
	JobID       string        `json:"job_id"`
	Tenant      string        `json:"tenant"`
	ScheduledAt time.Time     `json:"scheduled_at"` // nominal fire time: part of the idempotency key
	PlannedAt   time.Time     `json:"planned_at"`   // nominal + spread offset: lateness is measured from here
	DueAt       time.Time     `json:"due_at"`       // when it may be dispatched (later if smeared or retrying)
	Priority    Priority      `json:"priority"`
	Attempt     int           `json:"attempt"`
	MaxAttempts int           `json:"max_attempts"`
	Timeout     time.Duration `json:"timeout"`
	State       string        `json:"state"`
	Reason      string        `json:"reason,omitempty"`
	CatchUp     bool          `json:"catch_up,omitempty"`
	FiredBy     string        `json:"fired_by"`
	FenceToken  uint64        `json:"fence_token"`
	FirstStart  time.Time     `json:"first_start,omitempty"`
	FinishedAt  time.Time     `json:"finished_at,omitempty"`
	LeaseOwner  string        `json:"lease_owner,omitempty"`
	WorkflowRun string        `json:"workflow_run,omitempty"`
	Step        string        `json:"step,omitempty"`
	Work        WorkSpec      `json:"-"`

	leaseToken      uint64
	visibleAt       time.Time
	cancelRequested bool
	seq             uint64
	readySeq        uint64
	evicted         bool // no longer in the job's history: forgotten once it is finished
}

// IdemKey is the run's idempotency key: retries and redeliveries of the
// same run share it, a different fire time or step never does.
func (r *Run) IdemKey() string { return RunKey(r.JobID, r.ScheduledAt, r.Step) }

// RunKey builds an idempotency key.
func RunKey(jobID string, scheduled time.Time, step string) string {
	k := jobID + "@" + scheduled.UTC().Format(time.RFC3339Nano)
	if step != "" {
		k += "/" + step
	}
	return k
}

// Lateness is first start minus planned time (zero until it starts).
func (r *Run) Lateness() time.Duration {
	if r.FirstStart.IsZero() {
		return 0
	}
	return r.FirstStart.Sub(r.PlannedAt)
}

// WorkflowRun tracks one run of a DAG.
type WorkflowRun struct {
	ID          string              `json:"workflow_run_id"`
	JobID       string              `json:"job_id"`
	ScheduledAt time.Time           `json:"scheduled_at"`
	State       string              `json:"state"` // scheduled (behind a catch-up run), running, succeeded, failed, cancelled
	Steps       map[string]*StepRun `json:"steps"`
	Order       []string            `json:"order"`

	started int // steps started so far
	rows    int // step runs the store still keeps
}

// WorkflowFailed is the state of a workflow run with a dead step.
const WorkflowFailed = "failed"

// StepRun is the state of one step in a workflow run.
type StepRun struct {
	Name      string   `json:"name"`
	DependsOn []string `json:"depends_on,omitempty"`
	State     string   `json:"state"` // waiting, or a run state
	RunID     string   `json:"run_id,omitempty"`
	Started   int      `json:"start_order,omitempty"`

	work WorkSpec
}
