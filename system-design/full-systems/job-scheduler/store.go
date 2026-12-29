// Store is the scheduler's database: the single source of truth that every
// scheduler node and worker talks to. In production this would be a SQL
// database (or etcd plus a SQL database); here it is in memory behind one
// mutex, which gives the same guarantee the design relies on: every
// operation is a linearizable transaction on the primary.
//
// Tables it models (README "Data model"):
//
//	jobs        (job_id PK, tenant_id, partition, spec, version, paused, next_fire_at)
//	due_index   (partition, due_minute, job_id) PK: the bucket index
//	leases      (partition PK, owner, token, expires_at)
//	members     (node PK, expires_at)
//	runs        (run_id PK, UNIQUE (job_id, scheduled_at, step), state, attempt, due_at, lease_token, visible_at)
//	executions  (idempotency_key PK, run_id, attempt, applied_at): the execution record
//	workflow_runs, dead_letters
//
// The three rules that make a run fire once and take effect once:
//
//  1. Fencing: a fire is committed only with the partition's current lease
//     token. A scheduler that paused past its lease (the zombie) is refused.
//  2. Unique run key: (job_id, scheduled_at) is unique, so a fire committed
//     twice creates one run.
//  3. Execution record: a worker applies the run's effect through the
//     execution record keyed by the idempotency key, so a redelivered run
//     (at-least-once queue) does not repeat the effect.
//
// Each rule can be switched off (StoreConfig.Bug*) so tests can show the
// bug it prevents.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"math/rand/v2"
	"slices"
	"sort"
	"sync"
	"time"
)

// Errors returned by the store.
var (
	ErrUnavailable    = errors.New("database unavailable")
	ErrFenced         = errors.New("fenced: a newer lease token exists for this partition")
	ErrStaleJob       = errors.New("job definition changed since it was read (version mismatch)")
	ErrNotFound       = errors.New("not found")
	ErrStaleLease     = errors.New("run lease is stale (expired, or the run moved on)")
	ErrNotCancellable = errors.New("run already finished")
	ErrKeyReused      = errors.New("this Idempotency-Key was already used for a different job")
)

// StoreConfig configures the store.
type StoreConfig struct {
	Clock            Clock
	Partitions       int                // default 16
	Fairness         string             // FairWFQ (default) or FairFIFO
	TenantWeights    map[string]float64 // default weight 1
	TenantMaxRunning int                // per-tenant cap on running runs (0: none; WFQ only, FIFO ignores it)
	Visibility       time.Duration      // run lease (visibility timeout), default 30 s
	Backoff          Backoff            // retry delays, default DefaultBackoff
	Seed             uint64             // retry jitter
	ReplicaLag       time.Duration      // how far behind ReplicaGetJob reads are
	DropFinished     bool               // forget finished runs (the simulation's memory saver)
	CatchUpLine      int                // fire_all with forbid: runs of one job that may wait behind the active one, default 100
	NewIndex         func() DueIndex    // default: minute buckets
	Metrics          *Metrics
	Logger           *slog.Logger
	// AfterCall runs after an operation, outside the lock: tests use it to
	// make the database slow (advance a manual clock).
	AfterCall func(op string)

	BugNoFencing         bool // accept fires from any lease token
	BugNoRunKey          bool // no unique (job_id, scheduled_at): a second fire makes a second run
	BugNoExecutionRecord bool // apply effects without the idempotency key
	BugNoVersionCheck    bool // commit fires computed from a stale copy of the job
}

type leaseRow struct {
	Owner   string
	Token   uint64
	Expires time.Time
}

// LeaseInfo describes a partition lease.
type LeaseInfo struct {
	Partition int       `json:"partition"`
	Owner     string    `json:"owner"`
	Token     uint64    `json:"token"`
	Expires   time.Time `json:"expires"`
}

type jobVersionAt struct {
	at   time.Time
	view JobView
}

type createKey struct {
	jobID       string
	fingerprint [sha256.Size]byte // of the request, so the key cannot stand for another job
}

type effectRecord struct {
	RunID   string
	Attempt int
	At      time.Time
}

type effectTotals struct{ keys, once, applied int }

// History limits. A finished run is forgotten, with its run key and its
// execution record, when it leaves its job's history: no lease and no plan
// can reach it any more. Dead runs stay for the dead-letter queue.
const (
	maxHistory      = 200 // runs kept per job
	maxTenantLabels = 200 // tenants with their own series in /metrics
)

// Store is the in-memory database.
type Store struct {
	mu      sync.Mutex
	cfg     StoreConfig
	clock   Clock
	rnd     *rand.Rand
	metrics *Metrics
	log     *slog.Logger
	down    bool

	jobs       map[string]*Job
	createKeys map[string]createKey // by tenant + Idempotency-Key
	history    map[string][]jobVersionAt
	index      []DueIndex
	leases     []leaseRow
	members    map[string]time.Time

	runs        map[string]*Run
	runKeys     map[string]string // idempotency key -> run id
	jobRuns     map[string][]string
	delayed     *pq[*Run]
	ready       *fairQueue
	inflight    *pq[inflightEntry]
	running     int
	tenantRun   map[string]int
	effects     map[string]effectRecord
	effectCount map[string]int
	dlq         []string
	workflows   map[string]*WorkflowRun
	waiting     int             // runs in state scheduled or retry_wait (the heap also holds cancelled ones)
	labelled    map[string]bool // tenants with a metric series of their own
	forgotten   effectTotals    // effects of runs that left the history
	finished    [][]any         // log lines of finished runs, written once the lock is free

	jobSeq, runSeq, wfSeq, seq, leaseSeq uint64
}

// NewStore creates an empty store.
func NewStore(cfg StoreConfig) *Store {
	if cfg.Partitions <= 0 {
		cfg.Partitions = 16
	}
	if cfg.Visibility <= 0 {
		cfg.Visibility = 30 * time.Second
	}
	if cfg.Backoff.Base <= 0 {
		cfg.Backoff = DefaultBackoff
	}
	if cfg.CatchUpLine <= 0 {
		cfg.CatchUpLine = 100
	}
	if cfg.NewIndex == nil {
		cfg.NewIndex = func() DueIndex { return NewBucketIndex(time.Minute) }
	}
	if cfg.Metrics == nil {
		cfg.Metrics = NewMetrics()
	}
	if cfg.Logger == nil {
		cfg.Logger = QuietLogger()
	}
	s := &Store{
		cfg: cfg, clock: clockOrReal(cfg.Clock), rnd: rand.New(rand.NewPCG(cfg.Seed, 0x5c4ed)),
		metrics: cfg.Metrics, log: cfg.Logger,
		jobs: map[string]*Job{}, createKeys: map[string]createKey{}, history: map[string][]jobVersionAt{},
		leases: make([]leaseRow, cfg.Partitions), members: map[string]time.Time{},
		runs: map[string]*Run{}, runKeys: map[string]string{}, jobRuns: map[string][]string{},
		delayed: newPQ(delayedLess), ready: newFairQueue(cfg.Fairness, cfg.TenantWeights),
		inflight: newPQ(inflightLess), tenantRun: map[string]int{},
		effects: map[string]effectRecord{}, effectCount: map[string]int{}, workflows: map[string]*WorkflowRun{},
		labelled: map[string]bool{},
	}
	for p := 0; p < cfg.Partitions; p++ {
		s.index = append(s.index, cfg.NewIndex())
	}
	one := func(f func() float64) func() map[string]float64 {
		return func() map[string]float64 { return map[string]float64{"": f()} }
	}
	reg := s.metrics.Registry
	reg.NewGaugeFunc("runs_queued", "Runs that are due and waiting for a worker.", nil,
		one(func() float64 { q, _, _ := s.Depths(); return float64(q) }))
	reg.NewGaugeFunc("runs_delayed", "Runs waiting for their due time (spread window, smear or retry backoff) or behind a catch-up run.", nil,
		one(func() float64 { _, d, _ := s.Depths(); return float64(d) }))
	reg.NewGaugeFunc("runs_running", "Runs leased by a worker.", nil,
		one(func() float64 { _, _, r := s.Depths(); return float64(r) }))
	reg.NewGaugeFunc("dead_letter_runs", "Runs in the dead-letter queue.", nil,
		one(func() float64 { s.mu.Lock(); defer s.mu.Unlock(); return float64(len(s.dlq)) }))
	reg.NewGaugeFunc("partitions_owned", "Partitions held under an unexpired lease, by owner.", []string{"owner"},
		func() map[string]float64 {
			s.mu.Lock()
			defer s.mu.Unlock()
			out := map[string]float64{}
			now := s.clock.Now()
			for _, l := range s.leases {
				if l.Owner != "" && now.Before(l.Expires) {
					out[JoinLabelValues(l.Owner)]++
				}
			}
			return out
		})
	return s
}

// Partitions returns the number of partitions.
func (s *Store) Partitions() int { return s.cfg.Partitions }

// Metrics returns the store's metrics.
func (s *Store) Metrics() *Metrics { return s.metrics }

// Now is the database's clock (SELECT now()).
func (s *Store) Now() time.Time { return s.clock.Now() }

// SetAvailable takes the database down (false) or brings it back.
func (s *Store) SetAvailable(up bool) {
	s.mu.Lock()
	s.down = !up
	s.mu.Unlock()
}

func (s *Store) begin(op string) (time.Time, error) {
	s.mu.Lock()
	if s.down {
		s.mu.Unlock()
		return time.Time{}, ErrUnavailable
	}
	return s.clock.Now(), nil
}

func (s *Store) end(op string) {
	lines := s.finished
	s.finished = nil
	s.mu.Unlock()
	for _, args := range lines { // outside the lock: a log nobody reads must not stop the store
		s.log.Info("run finished", args...)
	}
	if s.cfg.AfterCall != nil {
		s.cfg.AfterCall(op)
	}
}

// ---------------------------------------------------------------------------
// Jobs
// ---------------------------------------------------------------------------

func (s *Store) viewOf(j *Job) JobView {
	v := JobView{ID: j.ID, Spec: j.Spec, Kind: j.Spec.Kind(), Partition: j.Partition, Version: j.Version,
		Paused: j.Paused, Deleted: j.Deleted, NextFire: j.NextFire, LastFire: j.LastFire, ActiveRuns: len(j.active) + len(j.line),
		schedule: j.schedule, loc: j.loc}
	if !j.NextFire.IsZero() {
		v.PlannedNext = PlannedAt(j.ID, j.NextFire, j.Spec.Window)
	}
	return v
}

func (s *Store) reindex(j *Job) {
	idx := s.index[j.Partition]
	if j.Paused || j.Deleted || j.held || j.NextFire.IsZero() {
		idx.Remove(j.ID)
		return
	}
	idx.Set(j.ID, PlannedAt(j.ID, j.NextFire, j.Spec.Window))
}

func (s *Store) remember(j *Job, now time.Time) {
	if s.cfg.ReplicaLag <= 0 {
		return
	}
	h := append(s.history[j.ID], jobVersionAt{at: now, view: s.viewOf(j)})
	if len(h) > 8 {
		h = h[len(h)-8:]
	}
	s.history[j.ID] = h
}

// CreateJob stores a new job. A repeated idemKey for the same tenant
// returns the first job (created = false) instead of creating a second; the
// same key with a different job is refused with ErrKeyReused.
func (s *Store) CreateJob(spec JobSpec, idemKey string) (JobView, bool, error) {
	return s.CreateJobFrom(spec, idemKey, spec)
}

// CreateJobFrom is CreateJob for a spec computed from a request: replays are
// recognised by the request as the client sent it, because the spec of
// "run in 5 s" is a different time on every replay.
func (s *Store) CreateJobFrom(spec JobSpec, idemKey string, request any) (JobView, bool, error) {
	var fingerprint [sha256.Size]byte
	if idemKey != "" {
		body, err := json.Marshal(request)
		if err != nil {
			return JobView{}, false, err
		}
		fingerprint = sha256.Sum256(body)
	}
	spec.Defaults()
	sched, loc, err := spec.Validate()
	if err != nil {
		return JobView{}, false, err
	}
	now, err := s.begin("create_job")
	if err != nil {
		return JobView{}, false, err
	}
	defer s.end("create_job")
	if idemKey != "" {
		if first, ok := s.createKeys[spec.Tenant+"\x00"+idemKey]; ok {
			if first.fingerprint != fingerprint {
				return JobView{}, false, ErrKeyReused
			}
			return s.viewOf(s.jobs[first.jobID]), false, nil
		}
	}
	s.jobSeq++
	id := fmt.Sprintf("job-%06d", s.jobSeq)
	j := &Job{ID: id, Spec: spec, Partition: PartitionOf(id, s.cfg.Partitions), Version: 1, CreatedAt: now,
		schedule: sched, loc: loc, active: map[string]bool{}}
	if sched != nil {
		j.NextFire = sched.Next(now, loc)
	} else if spec.RunAt.IsZero() {
		j.NextFire = now
	} else {
		j.NextFire = spec.RunAt.UTC()
	}
	s.jobs[id] = j
	if idemKey != "" {
		s.createKeys[spec.Tenant+"\x00"+idemKey] = createKey{jobID: id, fingerprint: fingerprint}
	}
	s.reindex(j)
	s.remember(j, now)
	s.metrics.JobsCreated.Inc(spec.Kind())
	return s.viewOf(j), true, nil
}

// GetJob reads a job from the primary (strongly consistent).
func (s *Store) GetJob(id string) (JobView, error) {
	if _, err := s.begin("get_job"); err != nil {
		return JobView{}, err
	}
	defer s.end("get_job")
	j, ok := s.jobs[id]
	if !ok {
		return JobView{}, ErrNotFound
	}
	return s.viewOf(j), nil
}

// ReplicaGetJob reads a job from an asynchronous read replica that is
// ReplicaLag behind the primary: what the job looked like then.
func (s *Store) ReplicaGetJob(id string) (JobView, error) {
	now, err := s.begin("replica_get_job")
	if err != nil {
		return JobView{}, err
	}
	defer s.end("replica_get_job")
	j, ok := s.jobs[id]
	if !ok {
		return JobView{}, ErrNotFound
	}
	if s.cfg.ReplicaLag <= 0 {
		return s.viewOf(j), nil
	}
	cut := now.Add(-s.cfg.ReplicaLag)
	h := s.history[id]
	for i := len(h) - 1; i >= 0; i-- {
		if !h[i].at.After(cut) {
			return h[i].view, nil
		}
	}
	return JobView{}, ErrNotFound
}

func (s *Store) changeJob(id, op string, fn func(j *Job, now time.Time)) (JobView, error) {
	now, err := s.begin(op)
	if err != nil {
		return JobView{}, err
	}
	defer s.end(op)
	j, ok := s.jobs[id]
	if !ok || j.Deleted {
		return JobView{}, ErrNotFound
	}
	fn(j, now)
	j.Version++
	s.reindex(j)
	s.remember(j, now)
	return s.viewOf(j), nil
}

// PauseJob stops a job from firing (runs already queued still run).
func (s *Store) PauseJob(id string) (JobView, error) {
	return s.changeJob(id, "pause_job", func(j *Job, _ time.Time) { j.Paused = true })
}

// ResumeJob lets a paused job fire again. A cron job continues from now
// (fire times missed while paused are not misfires: the owner paused it);
// a one-off job whose time passed fires now, unless its misfire policy is
// skip. What was missed is decided by the planned time: a fire whose spread
// offset still lies ahead was not.
func (s *Store) ResumeJob(id string) (JobView, error) {
	return s.changeJob(id, "resume_job", func(j *Job, now time.Time) {
		if !j.Paused {
			return
		}
		j.Paused = false
		missed := func() bool {
			return !j.NextFire.IsZero() && PlannedAt(j.ID, j.NextFire, j.Spec.Window).Before(now)
		}
		if j.schedule == nil || !missed() {
			return
		}
		if from := now.Add(-j.Spec.Window); j.NextFire.Before(from) {
			j.NextFire = j.schedule.Next(from, j.loc) // anything earlier was planned before now
		}
		for missed() {
			j.NextFire = j.schedule.Next(j.NextFire, j.loc)
		}
	})
}

// DeleteJob removes a job from the schedule (its history stays).
func (s *Store) DeleteJob(id string) (JobView, error) {
	return s.changeJob(id, "delete_job", func(j *Job, _ time.Time) { j.Deleted = true })
}

// JobRuns returns up to limit of a job's most recent runs, newest first.
func (s *Store) JobRuns(jobID string, limit int) ([]Run, error) {
	if _, err := s.begin("job_runs"); err != nil {
		return nil, err
	}
	defer s.end("job_runs")
	if _, ok := s.jobs[jobID]; !ok {
		return nil, ErrNotFound
	}
	ids := s.jobRuns[jobID]
	var out []Run
	for i := len(ids) - 1; i >= 0 && (limit <= 0 || len(out) < limit); i-- {
		if r, ok := s.runs[ids[i]]; ok {
			out = append(out, *r)
		}
	}
	return out, nil
}

// GetRun returns one run.
func (s *Store) GetRun(id string) (Run, error) {
	if _, err := s.begin("get_run"); err != nil {
		return Run{}, err
	}
	defer s.end("get_run")
	r, ok := s.runs[id]
	if !ok {
		return Run{}, ErrNotFound
	}
	return *r, nil
}

// GetWorkflow returns a copy of a workflow run.
func (s *Store) GetWorkflow(id string) (WorkflowRun, error) {
	if _, err := s.begin("get_workflow"); err != nil {
		return WorkflowRun{}, err
	}
	defer s.end("get_workflow")
	wf, ok := s.workflows[id]
	if !ok {
		return WorkflowRun{}, ErrNotFound
	}
	cp := *wf
	cp.Steps = map[string]*StepRun{}
	for k, v := range wf.Steps {
		st := *v
		if r := s.runs[st.RunID]; r != nil {
			st.State = r.State // running or retry_wait is known to the run only
		}
		cp.Steps[k] = &st
	}
	return cp, nil
}

// ---------------------------------------------------------------------------
// Membership and partition leases
// ---------------------------------------------------------------------------

// NodeHeartbeat records that a scheduler node is alive for ttl.
func (s *Store) NodeHeartbeat(node string, ttl time.Duration) error {
	now, err := s.begin("node_heartbeat")
	if err != nil {
		return err
	}
	defer s.end("node_heartbeat")
	s.members[node] = now.Add(ttl)
	return nil
}

// LiveNodes returns the nodes whose heartbeat has not expired, sorted.
func (s *Store) LiveNodes() ([]string, error) {
	now, err := s.begin("live_nodes")
	if err != nil {
		return nil, err
	}
	defer s.end("live_nodes")
	var out []string
	for n, exp := range s.members {
		if now.Before(exp) {
			out = append(out, n)
		}
	}
	sort.Strings(out)
	return out, nil
}

// AcquireLease takes partition p for node if the lease is free or expired,
// with a new fencing token (one more than any token ever issued for p).
func (s *Store) AcquireLease(p int, node string, ttl time.Duration) (uint64, bool, error) {
	now, err := s.begin("acquire_lease")
	if err != nil {
		return 0, false, err
	}
	defer s.end("acquire_lease")
	l := &s.leases[p]
	if l.Owner != "" && l.Owner != node && now.Before(l.Expires) {
		return 0, false, nil
	}
	l.Token++
	l.Owner, l.Expires = node, now.Add(ttl)
	s.metrics.LeaseEvents.Inc("acquired")
	return l.Token, true, nil
}

// RenewLease extends a lease the node still holds with the same token.
func (s *Store) RenewLease(p int, node string, token uint64, ttl time.Duration) (bool, error) {
	now, err := s.begin("renew_lease")
	if err != nil {
		return false, err
	}
	defer s.end("renew_lease")
	l := &s.leases[p]
	if l.Owner != node || l.Token != token || !now.Before(l.Expires) {
		s.metrics.LeaseEvents.Inc("lost")
		return false, nil
	}
	l.Expires = now.Add(ttl)
	return true, nil
}

// ReleaseLease gives a partition up (a handover to its preferred owner).
func (s *Store) ReleaseLease(p int, node string, token uint64) error {
	now, err := s.begin("release_lease")
	if err != nil {
		return err
	}
	defer s.end("release_lease")
	l := &s.leases[p]
	if l.Owner == node && l.Token == token {
		l.Owner, l.Expires = "", now
		s.metrics.LeaseEvents.Inc("released")
	}
	return nil
}

// Leases returns every partition lease.
func (s *Store) Leases() []LeaseInfo {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]LeaseInfo, len(s.leases))
	for p, l := range s.leases {
		out[p] = LeaseInfo{Partition: p, Owner: l.Owner, Token: l.Token, Expires: l.Expires}
	}
	return out
}

// ---------------------------------------------------------------------------
// Firing
// ---------------------------------------------------------------------------

// DueJobs returns jobs of partition p whose planned next fire is at or
// before now, earliest first (an index range scan on due_index).
func (s *Store) DueJobs(p int, now time.Time, limit int) ([]JobView, error) {
	if _, err := s.begin("due_jobs"); err != nil {
		return nil, err
	}
	defer s.end("due_jobs")
	var out []JobView
	for _, e := range s.index[p].Due(now, limit) {
		if j, ok := s.jobs[e.JobID]; ok {
			out = append(out, s.viewOf(j))
		}
	}
	return out, nil
}

// ReplicaDueJobs is DueJobs answered by the lagging read replica: the jobs
// that were due according to the replica's (ReplicaLag old) copy. A replica
// has its own copy of the index; here it is a scan of the snapshots.
func (s *Store) ReplicaDueJobs(p int, now time.Time, limit int) ([]JobView, error) {
	if _, err := s.begin("replica_due_jobs"); err != nil {
		return nil, err
	}
	defer s.end("replica_due_jobs")
	cut := now.Add(-s.cfg.ReplicaLag)
	var out []JobView
	for _, h := range s.history {
		for i := len(h) - 1; i >= 0; i-- {
			if h[i].at.After(cut) {
				continue
			}
			v := h[i].view
			if v.Partition == p && !v.Paused && !v.Deleted && !v.NextFire.IsZero() && !v.PlannedNext.After(now) {
				out = append(out, v)
			}
			break
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	if limit > 0 && len(out) > limit {
		out = out[:limit]
	}
	return out, nil
}

// PlannedRun is one run a scheduler wants to create.
type PlannedRun struct {
	ScheduledAt time.Time
	PlannedAt   time.Time
	DueAt       time.Time
	CatchUp     bool
}

// FirePlan is what a scheduler node decided for one due job.
type FirePlan struct {
	Partition int
	Node      string
	Token     uint64
	JobID     string
	Version   int64
	Runs      []PlannedRun
	Next      time.Time // nominal next fire time after this commit (zero: none)
	Misfired  int       // fire times later than the misfire threshold
	Skipped   int       // of those, dropped by the misfire policy
	Policy    string
}

// FireResult says what a commit did.
type FireResult struct {
	Created        []string
	Duplicates     int
	SkippedOverlap int
	Replaced       int
	Left           int // missed times not created yet: the job's line of waiting runs is full
}

// CommitFire records a fire in one transaction: check the fencing token
// and the job version, create the runs (unique by job and scheduled
// time), apply the concurrency policy, queue them and move the job to its
// next fire time in the due index.
func (s *Store) CommitFire(plan FirePlan) (FireResult, error) {
	now, err := s.begin("commit_fire")
	if err != nil {
		return FireResult{}, err
	}
	defer s.end("commit_fire")
	var res FireResult
	if !s.cfg.BugNoFencing && plan.Token < s.leases[plan.Partition].Token {
		s.metrics.FireRejected.Inc("fenced")
		return res, ErrFenced
	}
	j, ok := s.jobs[plan.JobID]
	if !ok || j.Deleted {
		s.metrics.FireRejected.Inc("gone")
		if ok {
			s.reindex(j)
		}
		return res, ErrNotFound
	}
	if !s.cfg.BugNoVersionCheck && plan.Version != j.Version {
		s.metrics.FireRejected.Inc("stale_job")
		return res, ErrStaleJob
	}
	if j.Paused && !s.cfg.BugNoVersionCheck {
		s.reindex(j)
		return res, nil
	}
	fired := len(plan.Runs)
	for i, pr := range plan.Runs {
		key := RunKey(j.ID, pr.ScheduledAt, "")
		if !s.cfg.BugNoRunKey {
			if _, dup := s.runKeys[key]; dup {
				res.Duplicates++
				s.metrics.Fires.Inc("duplicate")
				continue
			}
		}
		// Concurrency policy: is an earlier run of this job still active?
		wait := false
		if len(j.active) > 0 {
			switch j.Spec.Concurrency {
			case ConcurrencyForbid:
				if wait = j.waitsInLine(pr); wait {
					break
				}
				r := s.newRun(j, pr, plan, "", "")
				r.State, r.Reason, r.FinishedAt = RunSkipped, "previous run still active (concurrency forbid)", now
				s.runKeys[key] = r.ID
				s.track(r)
				res.SkippedOverlap++
				s.metrics.Fires.Inc("skipped_overlap")
				s.metrics.RunsFinished.Inc(RunSkipped)
				continue
			case ConcurrencyReplace:
				for _, id := range sortedKeys(j.active) {
					s.cancelActive(j, id, "replaced by a newer run", now)
					res.Replaced++
				}
				s.metrics.Fires.Inc("replaced")
			}
		}
		if wait && len(j.line) >= s.cfg.CatchUpLine {
			// The line is full: the job stays due from this time on, and the
			// scheduler sees it again when the line is half empty.
			for _, left := range plan.Runs[i:] {
				if left.CatchUp {
					res.Left++
				}
			}
			plan.Next, fired, j.held = pr.ScheduledAt, i, true
			break
		}
		if wait || (j.behind && j.oneByOne()) {
			// Only the first missed run of a catch-up is smeared: its offset has
			// spread the job already, and one offset per run would hold it back.
			pr.DueAt = pr.PlannedAt
		}
		f := fire{pr: pr, node: plan.Node, token: plan.Token}
		if len(j.Spec.Workflow) > 0 {
			wf := s.newWorkflow(j, pr)
			f.id = wf.ID
		} else {
			r := s.newRun(j, pr, plan, "", "")
			s.track(r)
			f.id = r.ID
		}
		s.runKeys[key] = f.id
		res.Created = append(res.Created, f.id)
		if wait {
			if r := s.runs[f.id]; r != nil {
				s.setState(r, RunScheduled)
			}
			j.line, j.behind = append(j.line, f), true
		} else {
			j.behind = pr.CatchUp
			s.start(j, f, now)
		}
		s.metrics.Fires.Inc("created")
	}
	if plan.Skipped > 0 {
		s.metrics.MisfiredTimes.Add(float64(plan.Skipped), plan.Policy, "skipped")
	}
	if n := plan.Misfired - plan.Skipped - res.Left; n > 0 {
		s.metrics.MisfiredTimes.Add(float64(n), plan.Policy, "fired")
	}
	if fired > 0 {
		j.LastFire = plan.Runs[fired-1].ScheduledAt
	}
	j.NextFire = plan.Next
	s.reindex(j)
	s.remember(j, now)
	return res, nil
}

// waitsInLine says whether a fire that meets an active run waits for it
// instead of being skipped (concurrency forbid): fire_all promises every
// missed time, so missed times run one after another, and new times join
// them until the job is back on schedule.
func (j *Job) waitsInLine(pr PlannedRun) bool { return j.oneByOne() && (pr.CatchUp || j.behind) }

func (j *Job) oneByOne() bool {
	return j.Spec.Misfire == MisfireFireAll && j.Spec.Concurrency == ConcurrencyForbid
}

// start makes a fire the job's active run and queues it (a workflow: its
// first steps).
func (s *Store) start(j *Job, f fire, now time.Time) {
	j.active[f.id] = true
	if wf := s.workflows[f.id]; wf != nil {
		s.startWorkflow(j, wf, f, now)
	} else {
		s.enqueue(s.runs[f.id], now)
	}
}

// ended takes a finished run (or workflow run) off the job and starts the
// next one in line.
func (s *Store) ended(j *Job, id string, now time.Time) {
	if j.active[id] {
		delete(j.active, id)
	} else if len(j.line) > 0 { // cancelled while it waited
		j.line = slices.DeleteFunc(j.line, func(f fire) bool { return f.id == id })
	}
	if len(j.active) == 0 && len(j.line) > 0 {
		next := j.line[0]
		j.line = j.line[1:]
		s.start(j, next, now)
	}
	if j.held && len(j.line) <= s.cfg.CatchUpLine/2 {
		j.held = false
		s.reindex(j)
	}
}

func sortedKeys(m map[string]bool) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}

func (s *Store) newRun(j *Job, pr PlannedRun, plan FirePlan, wfID, step string) *Run {
	s.runSeq++
	s.seq++
	r := &Run{ID: fmt.Sprintf("run-%07d", s.runSeq), JobID: j.ID, Tenant: j.Spec.Tenant, ScheduledAt: pr.ScheduledAt,
		PlannedAt: pr.PlannedAt, DueAt: pr.DueAt, Priority: j.Spec.Priority, MaxAttempts: j.Spec.MaxAttempts,
		Timeout: j.Spec.Timeout, CatchUp: pr.CatchUp, FiredBy: plan.Node, FenceToken: plan.Token,
		WorkflowRun: wfID, Step: step, Work: j.Spec.Work, seq: s.seq}
	if r.DueAt.Before(r.PlannedAt) {
		r.DueAt = r.PlannedAt
	}
	return r
}

func (s *Store) track(r *Run) {
	s.runs[r.ID] = r
	if wf := s.workflows[r.WorkflowRun]; wf != nil {
		wf.rows++
	}
	if s.cfg.DropFinished {
		return // the simulation keeps no per-job history
	}
	ids := append(s.jobRuns[r.JobID], r.ID)
	if len(ids) > maxHistory {
		if old := s.runs[ids[0]]; old != nil {
			old.evicted = true
			s.forget(old)
		}
		ids = ids[1:]
	}
	s.jobRuns[r.JobID] = ids
}

// forget removes a finished run that left its job's history, together with
// its run key, its execution record and, with its last step, its workflow
// run. Until it is finished it stays; so does a dead run (dead-letter queue).
// A run can get here twice: the step it starts when it ends may push it out.
func (s *Store) forget(r *Run) {
	if !r.evicted || !Terminal(r.State) || r.State == RunDead || s.runs[r.ID] == nil {
		return
	}
	key := r.IdemKey()
	delete(s.runs, r.ID)
	delete(s.runKeys, key)
	delete(s.effects, key)
	if n := s.effectCount[key]; n > 0 {
		s.forgotten.keys++
		s.forgotten.applied += n
		if n == 1 {
			s.forgotten.once++
		}
		delete(s.effectCount, key)
	}
	if wf := s.workflows[r.WorkflowRun]; wf != nil {
		if wf.rows--; wf.rows == 0 && Terminal(wf.State) {
			delete(s.workflows, wf.ID)
			delete(s.runKeys, RunKey(wf.JobID, wf.ScheduledAt, ""))
		}
	}
}

// setState moves a run to a state and keeps the count of waiting runs right
// (the delayed heap drops a cancelled run only when its time comes).
func (s *Store) setState(r *Run, state string) {
	waits := func(st string) bool { return st == RunScheduled || st == RunRetryWait }
	if waits(r.State) {
		s.waiting--
	}
	if waits(state) {
		s.waiting++
	}
	r.State = state
}

func (s *Store) enqueue(r *Run, now time.Time) {
	if r.DueAt.After(now) {
		s.setState(r, RunScheduled)
		s.delayed.push(r)
		return
	}
	s.setState(r, RunQueued)
	s.ready.push(r)
}

// cancelActive cancels an active run or workflow run of j (replace policy).
func (s *Store) cancelActive(j *Job, id string, reason string, now time.Time) {
	if wf, ok := s.workflows[id]; ok {
		for _, name := range wf.Order {
			if st := wf.Steps[name]; st.RunID != "" {
				if r := s.runs[st.RunID]; r != nil && !Terminal(r.State) {
					s.cancelRun(r, reason, now)
				}
			} else if st.State == "waiting" {
				st.State = RunCancelled
			}
		}
		s.maybeFinishWorkflow(wf, now)
		return
	}
	if r := s.runs[id]; r != nil && !Terminal(r.State) {
		s.cancelRun(r, reason, now)
	}
}

func (s *Store) cancelRun(r *Run, reason string, now time.Time) {
	switch r.State {
	case RunQueued:
		s.ready.removed()
		s.finish(r, RunCancelled, reason, now)
	case RunScheduled, RunRetryWait:
		s.finish(r, RunCancelled, reason, now)
	case RunRunning:
		r.cancelRequested = true
		r.Reason = reason
	}
}

// ---------------------------------------------------------------------------
// Workflows
// ---------------------------------------------------------------------------

func (s *Store) newWorkflow(j *Job, pr PlannedRun) *WorkflowRun {
	order, _ := TopoOrder(j.Spec.Workflow)
	s.wfSeq++
	wf := &WorkflowRun{ID: fmt.Sprintf("wf-%06d", s.wfSeq), JobID: j.ID, ScheduledAt: pr.ScheduledAt, State: RunScheduled,
		Steps: map[string]*StepRun{}, Order: order}
	for _, st := range j.Spec.Workflow {
		wf.Steps[st.Name] = &StepRun{Name: st.Name, DependsOn: st.DependsOn, State: "waiting", work: st.Work}
	}
	s.workflows[wf.ID] = wf
	return wf
}

func (s *Store) startWorkflow(j *Job, wf *WorkflowRun, f fire, now time.Time) {
	wf.State = "running"
	for _, name := range wf.Order {
		if len(wf.Steps[name].DependsOn) == 0 {
			s.startStep(j, wf, name, f.pr, FirePlan{Node: f.node, Token: f.token}, now)
		}
	}
}

func (s *Store) startStep(j *Job, wf *WorkflowRun, name string, pr PlannedRun, plan FirePlan, now time.Time) {
	st := wf.Steps[name]
	r := s.newRun(j, pr, plan, wf.ID, name)
	r.Work = st.work
	st.RunID = r.ID
	wf.started++
	st.Started = wf.started
	s.runKeys[r.IdemKey()] = r.ID
	s.track(r)
	s.enqueue(r, now)
	st.State = r.State
}

func (s *Store) stepFinished(r *Run, now time.Time) {
	wf := s.workflows[r.WorkflowRun]
	if wf == nil {
		return
	}
	st := wf.Steps[r.Step]
	st.State = r.State
	j := s.jobs[wf.JobID]
	switch r.State {
	case RunSucceeded:
		if wf.State != "running" {
			break
		}
		for _, name := range wf.Order {
			next := wf.Steps[name]
			if next.State != "waiting" {
				continue
			}
			ready := true
			for _, d := range next.DependsOn {
				ready = ready && wf.Steps[d].State == RunSucceeded
			}
			if ready && j != nil {
				s.startStep(j, wf, name, PlannedRun{ScheduledAt: wf.ScheduledAt, PlannedAt: now, DueAt: now},
					FirePlan{Node: r.FiredBy, Token: r.FenceToken}, now)
			}
		}
	default: // dead or cancelled: everything downstream can never run
		changed := true
		for changed {
			changed = false
			for _, name := range wf.Order {
				next := wf.Steps[name]
				if next.State != "waiting" {
					continue
				}
				for _, d := range next.DependsOn {
					if ds := wf.Steps[d].State; ds == RunDead || ds == RunCancelled || ds == RunUpstreamFailed {
						next.State = RunUpstreamFailed
						changed = true
						s.metrics.RunsFinished.Inc(RunUpstreamFailed)
						break
					}
				}
			}
		}
	}
	s.maybeFinishWorkflow(wf, now)
}

func (s *Store) maybeFinishWorkflow(wf *WorkflowRun, now time.Time) {
	if wf.State != "running" {
		return
	}
	count := map[string]int{}
	for _, st := range wf.Steps {
		if !Terminal(st.State) { // waiting, queued or running
			return
		}
		count[st.State]++
	}
	switch {
	case count[RunSucceeded] == len(wf.Steps):
		wf.State = RunSucceeded
	case count[RunDead] == 0: // nothing failed: somebody cancelled a step
		wf.State = RunCancelled
	default:
		wf.State = WorkflowFailed
	}
	if j := s.jobs[wf.JobID]; j != nil {
		s.ended(j, wf.ID, now)
	}
}

// ---------------------------------------------------------------------------
// Dispatch: the queue workers lease runs from (at-least-once delivery)
// ---------------------------------------------------------------------------

// RunLease is what a worker gets: a run to execute and the token that
// proves it still holds the run.
type RunLease struct {
	RunID       string
	Token       uint64
	JobID       string
	Tenant      string
	IdemKey     string
	Attempt     int
	MaxAttempts int
	Timeout     time.Duration
	Work        WorkSpec
	ScheduledAt time.Time
	PlannedAt   time.Time
	Step        string
	CatchUp     bool          // fired late by the misfire policy
	Lateness    time.Duration // first start minus planned time (zero on retries)
}

// promote moves due delayed runs to the ready queue and turns expired run
// leases into failed attempts (the visibility timeout).
func (s *Store) promote(now time.Time) {
	for s.delayed.Len() > 0 && !s.delayed.peek().DueAt.After(now) {
		r := s.delayed.pop()
		if r.State == RunScheduled || r.State == RunRetryWait {
			s.setState(r, RunQueued)
			s.ready.push(r)
		}
	}
	for s.inflight.Len() > 0 && !s.inflight.peek().at.After(now) {
		e := s.inflight.pop()
		r := s.runs[e.runID]
		if r == nil || r.State != RunRunning || r.leaseToken != e.token || r.visibleAt.After(now) {
			continue // finished, re-leased, or extended by a heartbeat
		}
		s.metrics.Attempts.Inc("lease_expired")
		s.failAttempt(r, "lease expired: no heartbeat within the visibility timeout", now)
	}
}

// LeaseRun gives the next run (by the fairness policy) to a worker for the
// visibility timeout.
func (s *Store) LeaseRun(worker string) (RunLease, bool, error) {
	now, err := s.begin("lease_run")
	if err != nil {
		return RunLease{}, false, err
	}
	defer s.end("lease_run")
	s.promote(now)
	var allowed func(string) bool
	if s.cfg.TenantMaxRunning > 0 {
		allowed = func(t string) bool { return s.tenantRun[t] < s.cfg.TenantMaxRunning }
	}
	r := s.ready.pop(allowed)
	if r == nil {
		return RunLease{}, false, nil
	}
	s.leaseSeq++
	r.State, r.LeaseOwner, r.leaseToken = RunRunning, worker, s.leaseSeq
	r.Attempt++
	r.visibleAt = now.Add(s.cfg.Visibility)
	s.inflight.push(inflightEntry{runID: r.ID, token: r.leaseToken, at: r.visibleAt})
	s.running++
	s.tenantRun[r.Tenant]++
	l := RunLease{RunID: r.ID, Token: r.leaseToken, JobID: r.JobID, Tenant: r.Tenant, IdemKey: r.IdemKey(),
		Attempt: r.Attempt, MaxAttempts: r.MaxAttempts, Timeout: r.Timeout, Work: r.Work,
		ScheduledAt: r.ScheduledAt, PlannedAt: r.PlannedAt, Step: r.Step, CatchUp: r.CatchUp}
	if r.FirstStart.IsZero() {
		r.FirstStart = now
		l.Lateness = r.Lateness()
		s.metrics.Lateness.Observe(l.Lateness.Seconds())
		s.metrics.RunsStarted.Inc(s.tenantLabel(r.Tenant))
	}
	return l, true, nil
}

// tenantLabel is the tenant's name in /metrics. Tenant names come from
// clients, so only the first maxTenantLabels get a series of their own.
func (s *Store) tenantLabel(tenant string) string {
	if !s.labelled[tenant] {
		if len(s.labelled) >= maxTenantLabels {
			return "other"
		}
		s.labelled[tenant] = true
	}
	return tenant
}

// Heartbeat extends a run lease. cancel is true when the run was cancelled
// and the worker should stop.
func (s *Store) Heartbeat(runID string, token uint64) (cancel bool, err error) {
	now, err := s.begin("heartbeat")
	if err != nil {
		return false, err
	}
	defer s.end("heartbeat")
	r := s.runs[runID]
	if r == nil || r.State != RunRunning || r.leaseToken != token {
		return false, ErrStaleLease
	}
	r.visibleAt = now.Add(s.cfg.Visibility)
	s.inflight.push(inflightEntry{runID: r.ID, token: token, at: r.visibleAt})
	return r.cancelRequested, nil
}

// ApplyEffect performs a run's side effect through the execution record:
// the first attempt with a given idempotency key applies it, every later
// one (a redelivery after a crash) finds the record and does nothing. It
// returns whether the effect was applied now. A worker that lost its run
// lease (a zombie) gets ErrStaleLease: its run may be dead or cancelled, and
// the API has already said so.
func (s *Store) ApplyEffect(runID string, token uint64, key string, attempt int) (bool, error) {
	now, err := s.begin("apply_effect")
	if err != nil {
		return false, err
	}
	defer s.end("apply_effect")
	if r := s.runs[runID]; r == nil || r.State != RunRunning || r.leaseToken != token {
		s.metrics.Effects.Inc("refused")
		return false, ErrStaleLease
	}
	if !s.cfg.BugNoExecutionRecord {
		if _, done := s.effects[key]; done {
			s.metrics.Effects.Inc("deduplicated")
			return false, nil
		}
		s.effects[key] = effectRecord{RunID: runID, Attempt: attempt, At: now}
	}
	s.effectCount[key]++
	s.metrics.Effects.Inc("applied")
	return true, nil
}

// Outcome of an attempt.
const (
	OutcomeOK        = "ok"
	OutcomeError     = "error"
	OutcomeTimeout   = "timeout"
	OutcomeCancelled = "cancelled"
)

// Complete reports the end of an attempt. A worker whose lease expired (the
// run was redelivered or finished meanwhile) gets ErrStaleLease and its
// report is ignored.
func (s *Store) Complete(runID string, token uint64, outcome, detail string, took time.Duration) error {
	now, err := s.begin("complete")
	if err != nil {
		return err
	}
	defer s.end("complete")
	r := s.runs[runID]
	if r == nil || r.State != RunRunning || r.leaseToken != token {
		s.metrics.StaleCompletes.Inc()
		return ErrStaleLease
	}
	s.metrics.Attempts.Inc(outcome)
	s.metrics.RunDuration.Observe(took.Seconds())
	switch outcome {
	case OutcomeOK:
		s.release(r)
		s.finish(r, RunSucceeded, "", now)
	case OutcomeCancelled:
		s.release(r)
		s.finish(r, RunCancelled, r.Reason, now) // the reason the cancel request gave
	default:
		reason := outcome
		if detail != "" {
			reason += ": " + detail
		}
		s.failAttempt(r, reason, now)
	}
	return nil
}

func (s *Store) release(r *Run) {
	s.running--
	s.tenantRun[r.Tenant]--
	r.LeaseOwner = ""
}

// failAttempt handles a failed attempt of a running run: retry after a
// jittered backoff, or dead-letter it after MaxAttempts.
func (s *Store) failAttempt(r *Run, reason string, now time.Time) {
	s.release(r)
	switch {
	case r.cancelRequested:
		s.finish(r, RunCancelled, r.Reason, now)
	case r.Attempt >= r.MaxAttempts:
		s.dlq = append(s.dlq, r.ID)
		s.finish(r, RunDead, reason, now)
	default:
		s.metrics.Retries.Inc()
		s.setState(r, RunRetryWait)
		r.Reason = reason
		r.DueAt = now.Add(s.cfg.Backoff.Delay(r.Attempt, s.rnd))
		s.seq++
		r.seq = s.seq
		s.delayed.push(r)
	}
}

func (s *Store) finish(r *Run, state, reason string, now time.Time) {
	s.setState(r, state)
	r.FinishedAt, r.Reason = now, reason
	s.metrics.RunsFinished.Inc(state)
	if r.WorkflowRun != "" {
		s.stepFinished(r, now)
	} else if j := s.jobs[r.JobID]; j != nil {
		s.ended(j, r.ID, now)
	}
	if s.log.Enabled(context.Background(), slog.LevelInfo) {
		s.finished = append(s.finished, []any{"job_id", r.JobID, "run_id", r.ID, "state", state, "attempt", r.Attempt,
			"scheduled_at", r.ScheduledAt, "reason", r.Reason})
	}
	if s.cfg.DropFinished && r.WorkflowRun == "" && state != RunDead {
		delete(s.runs, r.ID)
	}
	s.forget(r)
}

// CancelRun cancels a run: at once if it is waiting, at the worker's next
// heartbeat if it is running.
func (s *Store) CancelRun(runID string) (Run, error) {
	now, err := s.begin("cancel_run")
	if err != nil {
		return Run{}, err
	}
	defer s.end("cancel_run")
	r := s.runs[runID]
	if r == nil {
		return Run{}, ErrNotFound
	}
	if Terminal(r.State) {
		return *r, ErrNotCancellable
	}
	s.cancelRun(r, "cancelled by request", now)
	return *r, nil
}

// DeadLetters returns the runs in the dead-letter queue, oldest first.
func (s *Store) DeadLetters() []Run {
	s.mu.Lock()
	defer s.mu.Unlock()
	var out []Run
	for _, id := range s.dlq {
		if r, ok := s.runs[id]; ok {
			out = append(out, *r)
		} else {
			out = append(out, Run{ID: id, State: RunDead})
		}
	}
	return out
}

// EffectAudit counts the idempotency keys whose effect was applied, and
// those applied exactly once and more than once, over every run so far.
func (s *Store) EffectAudit() (keys, once, twice int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	keys, once = s.forgotten.keys+len(s.effectCount), s.forgotten.once
	for _, c := range s.effectCount {
		if c == 1 {
			once++
		}
	}
	return keys, once, keys - once
}

// EffectCounts returns how many times each idempotency key's effect was
// applied (exactly-once means every value is 1), for the runs still kept.
func (s *Store) EffectCounts() map[string]int {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make(map[string]int, len(s.effectCount))
	for k, v := range s.effectCount {
		out[k] = v
	}
	return out
}

// Stats is a snapshot of the store for GET /stats and tests.
type Stats struct {
	Jobs         int            `json:"jobs"`
	Runs         int            `json:"runs_created"`
	RunsByState  map[string]int `json:"runs_by_state"` // of the runs still kept
	Queued       int            `json:"queued"`
	Delayed      int            `json:"delayed"`
	Running      int            `json:"running"`
	QueuedTenant map[string]int `json:"queued_by_tenant"`
	DeadLetters  int            `json:"dead_letters"`
	Effects      int            `json:"effects_applied"`
	Workflows    int            `json:"workflow_runs"`
	Leases       []LeaseInfo    `json:"leases"`
	LiveNodes    []string       `json:"live_nodes"`
	OwnedByNode  map[string]int `json:"partitions_by_owner"`
}

// Stats returns a snapshot.
func (s *Store) Stats() Stats {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := s.clock.Now()
	st := Stats{Jobs: len(s.jobs), Runs: int(s.runSeq), RunsByState: map[string]int{}, Queued: s.ready.size,
		Delayed: s.waiting, Running: s.running, QueuedTenant: s.ready.depth(), DeadLetters: len(s.dlq),
		Workflows: int(s.wfSeq), Effects: s.forgotten.applied, OwnedByNode: map[string]int{}}
	for _, r := range s.runs {
		st.RunsByState[r.State]++
	}
	for _, c := range s.effectCount {
		st.Effects += c
	}
	for p, l := range s.leases {
		st.Leases = append(st.Leases, LeaseInfo{Partition: p, Owner: l.Owner, Token: l.Token, Expires: l.Expires})
		if l.Owner != "" && now.Before(l.Expires) {
			st.OwnedByNode[l.Owner]++
		}
	}
	for n, exp := range s.members {
		if now.Before(exp) {
			st.LiveNodes = append(st.LiveNodes, n)
		}
	}
	sort.Strings(st.LiveNodes)
	return st
}

// Depths returns queued, delayed and running counts (cheap, for gauges and
// the simulation).
func (s *Store) Depths() (queued, delayed, running int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.ready.size, s.waiting, s.running
}

// IndexExamined sums the due-index cost counters of every partition.
func (s *Store) IndexExamined() uint64 {
	s.mu.Lock()
	defer s.mu.Unlock()
	var n uint64
	for _, x := range s.index {
		n += x.Examined()
	}
	return n
}
